package taxi.battle

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import kotlin.math.abs

private val moscow = ZoneOffset.ofHours(3)
private val header = Regex("""^(\d{1,2}\.\d{1,2}\.\d{4}|\d{1,2} [а-яё]+(?: \d{4})?)\s*[·,|]\s*(\d{1,2}:\d{2})(?:\s*[·|].*)?$""", RegexOption.IGNORE_CASE)
private val numberLabel = Regex("""^(?:номер заказа|заказ №)\s*[:№]?\s*(\d{6,12})$""", RegexOption.IGNORE_CASE)
private val dates = listOf("d.M.uuuu", "d MMMM uuuu").map {
    DateTimeFormatter.ofPattern(it, Locale.forLanguageTag("ru")).withResolverStyle(ResolverStyle.STRICT)
}

internal data class CardHeader(val dateText: String, val date: LocalDate?, val startMinute: Int)
internal fun readCardHeader(line: String): CardHeader? {
    val match = header.matchEntire(line.trim().lowercase(Locale.ROOT)) ?: return null
    val date = match.groupValues[1]
    if (date.any(Char::isLetter) && date.split(' ')[1] !in listOf("января","февраля","марта","апреля","мая","июня","июля","августа","сентября","октября","ноября","декабря")) return null
    val parts = match.groupValues[2].split(':').map(String::toInt)
    val time = runCatching { LocalTime.of(parts[0],parts[1]) }.getOrNull() ?: return null
    return CardHeader(date, dates.firstNotNullOfOrNull { runCatching { LocalDate.parse(date,it) }.getOrNull() }, time.toSecondOfDay()/60)
}

// Only digits attached to the order label can enter the preview.
internal fun labelledNumbers(lines: List<OcrLine>): Set<String> = buildSet {
    for (line in lines) {
        numberLabel.matchEntire(line.text.trim())?.let { add(it.groupValues[1]) }
        if (line.norm == norm("Номер заказа")) {
            val candidates = lines.filter { it.text.matches(Regex("""\d{6,12}""")) &&
                (abs(it.cy-line.cy) < (line.bottom-line.top)/2 ||
                    (abs(it.cx-line.cx) < 70 && abs(it.cy-line.cy) <= (line.bottom-line.top)*2)) }
            candidates.forEach { add(it.text) }
        }
    }
}

internal fun verifiedTimeline(lines: List<OcrLine>, width: Int): Timeline? {
    val t = timeline(lines,width) ?: return null
    val steps = listOf("Создан" to t.created,"Выехал" to t.departed,"На месте" to t.arrived,"В пути" to t.picked,"Выполнено" to t.done)
    for ((label, seconds) in steps) {
        if (seconds !in 0..86399) return null
        val time = LocalTime.ofSecondOfDay(seconds.toLong()).format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        val row = lines.singleOrNull { it.norm.startsWith(norm(label)) } ?: return null
        if (lines.none { it.cx > width*.28 && it.text.trim().padStart(8,'0') == time &&
                    abs(it.cy-row.cy) <= (row.bottom-row.top)/2 }) return null
    }
    return t
}

internal data class PilotCard(
    val header: CardHeader?, val stages: Timeline?, val number: String?, val details: Details?,
    val cost: Cost?, val tips: Long?, val extra: CardExtra, val conflict: Boolean = false,
    val tax: Long? = null,
) {
    // The card header identifies the start; "Выполнено" supplies the finish, including midnight rollover.
    fun times(): Map<String,Long>? {
        val t = stages ?: return null
        val h = header ?: return null
        val date = h.date ?: return null
        if (h.startMinute != t.created/60) return null
        val midnight = date.atStartOfDay().toInstant(moscow).toEpochMilli()
        val done = midnight + t.done*1000L + (if (t.done < t.created) DAY else 0L)
        return t.epochs(done).takeIf { it["created"] == midnight + t.created*1000L }
    }

    fun assess(state: State, now: Long): PilotAssessment {
        val epochs = times()
        val end = epochs?.get("done")
        val created = epochs?.get("created")
        val shifts = if (end == null || created == null || end > now) emptyList() else state.shifts.filter {
            // An unclosed shift can survive for days. Its planned end bounds automatic attribution.
            created >= it.start && end <= (it.end ?: minOf(now,it.plannedEnd))
        }
        val issues = buildList {
            if (header?.date == null) add("Нет подтверждённой календарной даты с годом")
            if (stages == null) add("Не подтверждено время этапа «Выполнено»")
            if (header?.date != null && stages != null && epochs == null) add("Время заголовка расходится с этапами")
            if (end != null && shifts.isEmpty()) add("Время вне границ смены или в будущем")
            if (shifts.size > 1) add("Подходят несколько смен")
            if (number == null || !number.matches(Regex("""\d{6,12}"""))) add("Номер заказа не подтверждён")
            if (details?.tariff == null || details.meters == null) add("Не подтверждены тариф или пробег")
            if (conflict || (details != null && number != null && details.number != number)) add("Противоречивые поля карточки")
            if (cost == null || !cost.checked || cost.repaired || cost.fare <= 0 ||
                listOf(cost.service,cost.park,cost.other,cost.total).any { it < 0 } ||
                abs(cost.fare-cost.service-cost.park-cost.other-cost.total)>EPS || tips == null || tips < 0)
                add("Расчёт выплаты или чаевых неполон либо сомнителен")
            if (number != null && (state.orders.any { it.number == number } || state.loose.any { it.d.number == number }))
                add("Номер уже присутствует в истории или несвязанных деталях")
            if (shifts.singleOrNull()?.let { shift -> state.orders.any { it.shiftId == shift.id && it.number == null && it.fare == cost?.fare } } == true)
                add("В смене есть возможный дубль без номера")
        }
        return PilotAssessment(this, shifts.singleOrNull(), epochs, issues)
    }
}

internal data class PilotAssessment(val card: PilotCard, val shift: Shift?, val epochs: Map<String,Long>?, val issues: List<String>, val supplemental: List<PreviewField> = emptyList(), val review: RouteReview? = null, val historyDate: LocalDate? = null) {
    fun order(id: Long): Order {
        check(issues.isEmpty())
        val c = requireNotNull(card.cost)
        val t = requireNotNull(epochs)
        val x = card.extra
        val d = card.details
        return Order(id,requireNotNull(shift).id,c.fare,c.service,c.park,c.other,c.total,
            tips=requireNotNull(card.tips), number=card.number, tariff=d?.tariff, payment=d?.payment,
            durationSec=((t.getValue("done")-t.getValue("picked"))/1000).toInt(), meters=d?.meters,
            endAt=t.getValue("done"), timeSource=TimeSource.CARD, source="card",
            createdAt=t["created"],arrivedAt=t["arrived"],pickedAt=t["picked"],etaAt=t["eta"],
            surge=x.surge,commissionPct=x.commissionPct,commissionBasePct=x.commissionBasePct,
            modeFee=x.modeFee,vat=x.vat,loyaltyPts=x.loyaltyPts,card="Карточка без текста экрана")
    }

    fun fields(): List<PreviewField> = with(card) {
        val c = cost
        val x = extra
        val t = stages
        val uncertainMoney = c?.checked != true || c.repaired
        fun money(k: Long?) = k?.let(::rubK)
        fun span(a: Int?, b: Int?) = if (a == null || b == null) null else minSec(((b-a+86400)%86400).toLong())
        listOf(
            PreviewField("Номер заказа",number,conflict),
            PreviewField("Дата заголовка",header?.dateText,header?.date == null),
            PreviewField("Выполнено (МСК)",epochs?.get("done")?.let(::dateIso) ?: t?.let { LocalTime.ofSecondOfDay(it.done.toLong()).toString() }, epochs == null),
            PreviewField("Смена",shift?.let { s -> listOfNotNull(s.number?.let { "№$it" },dateIso(s.start)).joinToString(" · ") }),
            PreviewField("Тариф",details?.tariff), PreviewField("Оплата",details?.payment),
            PreviewField("Оплата пассажира",money(c?.fare),uncertainMoney),
            PreviewField("Выплата без чаевых",money(c?.total),uncertainMoney),
            PreviewField("Сервис с услугами",money(c?.service),uncertainMoney), PreviewField("Комиссия Яндекса",money(x.commission),true),
            PreviewField("Парк",money(c?.park),uncertainMoney), PreviewField("Прочие удержания",money(c?.other),uncertainMoney),
            PreviewField("Налог",money(tax)), PreviewField("Чаевые",money(tips)),
            PreviewField("Пробег, м",details?.meters?.toString()), PreviewField("Поездка",span(t?.picked,t?.done) ?: details?.durationSec?.let { minSec(it.toLong()) }),
            PreviewField("Подача",span(t?.created,t?.arrived)), PreviewField("Ожидание",span(t?.arrived,t?.picked)),
            PreviewField("Прибытие на подачу (МСК)",epochs?.get("arrived")?.let(::dateIso)),
            PreviewField("Ожидаемая подача (МСК)",epochs?.get("eta")?.let(::dateIso)),
            PreviewField("Повышенный спрос",money(x.surge),true), PreviewField("Режим дохода",money(x.modeFee),true),
            PreviewField("НДС",money(x.vat),true), PreviewField("Комиссия, %",x.commissionPct?.toString(),true),
            PreviewField("Базовая комиссия, %",x.commissionBasePct?.toString(),true), PreviewField("Баллы лояльности",x.loyaltyPts?.toString(),true)
        ).let { base -> base.map { f -> if (f.value == null) supplemental.firstOrNull { it.name==f.name && it.value!=null } ?: f else f } +
            supplemental.filter { it.value!=null && base.none { f -> f.name==it.name } } }
    }
}
internal data class PreviewField(val name: String, val value: String?, val doubtful: Boolean = false) {
    fun display() = "$name — " + when {
        value == null -> "отсутствует"
        doubtful -> "$value (сомнительно)"
        else -> "$value (распознано)"
    }
}

// Both side effects live behind the same gate; a failed commit cannot queue a report.
internal fun finishPilot(dryRun: Boolean, assessment: PilotAssessment, save: () -> Order, report: (Order) -> Unit) {
    if (dryRun || assessment.issues.isNotEmpty()) return
    report(save())
}
