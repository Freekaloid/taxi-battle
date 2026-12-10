package taxi.battle

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToLong

// Все деньги — в копейках (Long), длительности — в секундах, время — epoch-мс, расчёты суток — по Москве (UTC+3, без перевода часов).

const val HOUR = 3_600_000L
const val DAY = 24 * HOUR
const val MSK_OFFSET = 3 * HOUR
const val PAIR_MS = 3 * 60_000L          // два скриншота одного заказа делаются подряд
const val LIVE_SLACK_SEC = 60            // допуск на «скриншот сделан сразу после заказа»
const val EPS = 5L                       // Яндекс округляет строки по отдельности: «Итого» может расходиться на копейки
const val COMPARABLE_MS = 6 * HOUR       // короче — смена не идёт в норму и сравнения
const val FUEL = "Топливо"
val MSK: TimeZone = TimeZone.getTimeZone("GMT+3")

/** 04.12.2026 00:00 МСК — с этой даты смены получают номера эксперимента. */
const val EXPERIMENT_START = 1796331600000L

/** CARD — время начала из карточки заказа в истории Яндекс Про (автопилот) плюс длительность поездки. */
enum class TimeSource { REPORT, SCREENSHOT, MANUAL, UNKNOWN, CARD }

data class Settings(
    val commissionGoal: Long = 13_000_00,
    val boughtGoal: Long = 16_000_00,
    val buyCost: Long = 3_200_00,
    val fuel: Long = 2_500_00,
    val parkBoughtPct: Double = 4.5,
    val parkNormalPct: Double = 1.0,
    val nightStartHour: Int = 18,
    val shiftHours: Int = 12,
    val cars: List<String> = listOf("DongFeng Shine Max"),
    val experimentStart: Long = EXPERIMENT_START,
)

fun Settings.goalFor(bought: Boolean) = if (bought) boughtGoal else commissionGoal

data class Order(
    val id: Long,
    val shiftId: Long,
    val fare: Long,              // оплата от пассажира
    val service: Long,           // комиссия и услуги сервиса
    val park: Long,
    val other: Long,             // другие удержания (налог)
    val payout: Long,            // «Итого» на экране
    val tips: Long? = 0,
    val number: String? = null,
    val tariff: String? = null,
    val payment: String? = null,
    val durationSec: Int? = null,
    val meters: Int? = null,
    val endAt: Long? = null,     // null — реальное время заказа неизвестно (загружен задним числом)
    val timeSource: TimeSource = TimeSource.UNKNOWN,
    val shotAt: Long? = null,    // когда сделан скриншот; в аналитику времени не идёт
    val checked: Boolean = true, // сошлась ли арифметика
    val repaired: Boolean = false, // запятая восстановлена распознаванием по контрольной сумме
    val edited: Boolean = false,
    val source: String = "screenshot",
    // Из раскрытой карточки в истории Яндекс Про (автопилот). null — не снималось.
    val surge: Long? = null,              // повышенный спрос внутри оплаты
    val commissionPct: Double? = null,    // комиссия Яндекса за заказ, %
    val commissionBasePct: Double? = null,// без скидки за уровень лояльности, %
    val modeFee: Long? = null,            // режим дохода «Гибкий» / «Точка Б»
    val vat: Long? = null,                // НДС внутри комиссии Яндекса
    val priorityPts: Int? = null,
    val loyaltyPts: Int? = null,
    val card: String? = null,             // весь распознанный текст карточки — для анализа вне приложения
    // Этапы из раскрытой «Длительности поездки», epoch-мс.
    val createdAt: Long? = null,          // заказ создан (назначен)
    val arrivedAt: Long? = null,          // на месте подачи
    val pickedAt: Long? = null,           // пассажир сел — «В пути»
    val etaAt: Long? = null,              // ожидаемое время подачи
    val departedAt: Long? = null,
    val recognized: Map<String,String?> = emptyMap(),
    val tax: Long? = null, val serviceCommission: Long? = null, val finalPayout: Long? = null,
    val statedLoyaltySaving: Long? = null,
    val calendarConfirmedAt: Long? = null,
) {
    val cardPrice get() = recognized["Цена"]?.let(::signedKopecks)
    val additionalServices get() = recognized["Дополнительные услуги"]?.let(::signedKopecks)?.let { kotlin.math.abs(it) }
    val confirmedModeFee get() = recognized["Режим дохода"]?.let(::signedKopecks)?.let { kotlin.math.abs(it) }
    /** Подача: от назначения до «На месте» — время без пассажира на каждый заказ. */
    val pickupSec get() = if (createdAt != null && arrivedAt != null) (arrivedAt - createdAt) / 1000 else null
    /** Ожидание пассажира на месте. */
    val waitSec get() = if (arrivedAt != null && pickedAt != null) (pickedAt - arrivedAt) / 1000 else null
    /** Опоздание к подаче относительно ожидаемого (меньше нуля — приехал раньше). */
    val lateSec get() = if (arrivedAt != null && etaAt != null) (arrivedAt - etaAt) / 1000 else null
    /** Сколько сэкономила скидка за уровень лояльности (по проценту «снижена с …»). */
    val loyaltySaving get() = statedLoyaltySaving ?: if (commissionPct != null && commissionBasePct != null) Math.round(fare * (commissionBasePct - commissionPct) / 100) else null
    val hasDetails get() = number != null || durationSec != null || meters != null
    val startAt get() = if (endAt != null && durationSec != null) endAt - durationSec * 1000L else null
    val hasCard get() = card != null || recognized.isNotEmpty()
    val income get() = payout + (tips ?: 0L)
    val sortKey get() = endAt ?: shotAt ?: Long.MAX_VALUE
}

/** Доход или расход смены вне заказов: топливо, мойка, чаевые наличными, компенсация за отмену. */
data class Entry(val id: Long, val shiftId: Long, val kind: String, val amount: Long, val income: Boolean, val at: Long)

data class Break(val from: Long, val to: Long?)

data class Shift(
    val id: Long,
    val number: Int?,            // номер в эксперименте; у импортированной истории — null
    val car: String,
    val start: Long,
    val end: Long? = null,
    val plannedEnd: Long,
    val bought: Boolean,
    val buyCost: Long,
    val plannedFuel: Long,
    val goal: Long,              // ручная цель чистыми, фиксируется при старте
    val histNorm: Long? = null,  // историческая норма, фиксируется при старте
    val histNormN: Int = 0,
    val odoStart: Int? = null,
    val odoEnd: Int? = null,
    val breaks: List<Break> = emptyList(),
    val imported: Boolean = false,
    val test: Boolean = false,
) {
    val historicalBaseline get() = histNorm?.takeIf { histNormN >= 2 }
    val onBreak get() = breaks.isNotEmpty() && breaks.last().to == null
}

/** Экран «Детали заказа», к которому пока не нашёлся экран стоимости. */
data class Loose(val id: Long, val shiftId: Long, val at: Long, val d: Details)

data class State(
    val settings: Settings = Settings(),
    val shifts: List<Shift> = emptyList(),
    val orders: List<Order> = emptyList(),
    val entries: List<Entry> = emptyList(),
    val loose: List<Loose> = emptyList(),
    /** Заказ, чьи детали только что пришли повторно (id, время скриншота). Не сохраняется на диск. */
    val recent: Pair<Long, Long>? = null,
) {
    val active: Shift? get() = shifts.lastOrNull { it.end == null }
    fun ordersOf(s: Shift) = orders.filter { it.shiftId == s.id }.sortedWith(compareBy({ it.sortKey }, { it.id }))
    fun entriesOf(s: Shift) = entries.filter { it.shiftId == s.id }
    fun nextShiftNumber() = (shifts.mapNotNull { it.number }.maxOrNull() ?: 0) + 1
}

// ---------- Время по Москве ----------

fun mskHour(t: Long) = ((t + MSK_OFFSET) / HOUR % 24).toInt()
/** 0 = понедельник … 6 = воскресенье. */
fun mskDow(t: Long) = (((t + MSK_OFFSET) / DAY + 3) % 7).toInt()
fun isWeekend(t: Long) = mskDow(t) >= 5
/** 0 — будни (пн–чт), 1 — пятница, 2 — выходные. */
fun dayType(t: Long) = when (mskDow(t)) { 4 -> 1; 5, 6 -> 2; else -> 0 }
fun Shift.isNight(st: Settings) = ((mskHour(start) - st.nightStartHour + 24) % 24) < 12
fun bucketOf(t: Long) = ((t + MSK_OFFSET) / (3 * HOUR) % 8).toInt()
val BUCKETS = listOf("00–03", "03–06", "06–09", "09–12", "12–15", "15–18", "18–21", "21–00")

// ---------- Формат ----------

private fun grouped(n: Long) = String.format(Locale.ROOT, "%,d", n).replace(',', ' ')
/** Рубли без копеек: 1 523 ₽. */
fun rub(k: Long): String = (if (k < 0) "−" else "") + grouped((abs(k) + 50) / 100) + " ₽"
/** С копейками, если они есть: 1 003,45 ₽. */
fun rubK(k: Long): String = (if (k < 0) "−" else "") + grouped(abs(k) / 100) +
    (if (abs(k) % 100 != 0L) "," + (abs(k) % 100).toString().padStart(2, '0') else "") + " ₽"
fun pct(x: Double): String = String.format(Locale.ROOT, "%.2f", x).trimEnd('0').trimEnd('.').replace('.', ',') + "%"
fun pct1(x: Double): String = String.format(Locale.ROOT, "%.1f", x).replace('.', ',').replace('-', '−') + "%"
fun hm(sec: Long): String = (sec / 60).let { m -> if (m >= 60) "${m / 60} ч ${m % 60} мин" else "$m мин" }
fun hm(sec: Int): String = hm(sec.toLong())
fun mmss(sec: Int): String = "%d:%02d".format(sec / 60, sec % 60)
fun km(meters: Long): String = "${(meters + 500) / 1000} км"
fun clock(t: Long): String = SimpleDateFormat("HH:mm", Locale.ROOT).apply { timeZone = MSK }.format(Date(t))
fun clockSec(t: Long): String = SimpleDateFormat("HH:mm:ss", Locale.ROOT).apply { timeZone = MSK }.format(Date(t))
fun date(t: Long): String = SimpleDateFormat("d MMM, EEE", Locale("ru")).apply { timeZone = MSK }.format(Date(t))
fun dateIso(t: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = MSK }.format(Date(t))
/** Деление с округлением до ближайшего — для ставок «за час» и «за километр». */
fun divR(a: Long, b: Long): Long = if (a >= 0) (a + b / 2) / b else -((-a + b / 2) / b)
fun pctOf(part: Long, whole: Long): Double? = if (whole > 0) part * 100.0 / whole else null

// ---------- Разбор текста OCR ----------

/** Экран «Расчёт стоимости». Удержания положительные. checked — сошлось fare − удержания = total. */
data class Cost(val fare: Long, val service: Long, val park: Long, val other: Long, val total: Long, val checked: Boolean, val repaired: Boolean = false)

/** Экран «Детали заказа». */
data class Details(val number: String, val tariff: String?, val meters: Int?, val durationSec: Int?, val payment: String? = null)

/** unreadable — похоже на экран стоимости (есть суммы в рублях), но заказ собрать не удалось. */
data class Parsed(val cost: Cost?, val details: Details?, val unreadable: Boolean = false)

private const val SP = """[   ]"""
private const val N = """\d+(?:""" + SP + """\d{3})*(?:[.,]\d{1,2})?"""
private val TIME = Regex("""\d{1,3}:\d{2}(?::\d{2})?""")
private val NUM = Regex(N)
// Латинская модель ML Kit читает «₽» как «P», одиночный ноль — как «O», кириллицу — латинскими двойниками.
private val AMOUNT = Regex("""(?<![\dA-Za-z])(""" + N + """|O)\s?[P₽Р]\s?[vVyY]?(?![A-Za-z])""")
// Строка-сумма целиком: «-17,04 v», «1523 P v». Привязка к началу строки и запрет буквы после суммы
// отсекают подписи с карты: «N° 2 PHLIX», «nOPOroMINIOBO».
private val AMOUNT_LINE = Regex("""^[^\dA-Za-z]{0,2}(""" + N + """|O)\s?(?:[P₽Р]\s?[vVyY]?|[vV])(?![A-Za-z])""")
private val ORDER_NO = Regex("""(?<!\d)\d{6,}(?!\d)(?!\s?[P₽Р])""")
private const val DUR = """(?:(\d{1,2}):)?(\d{1,3}):(\d{2})"""
private val DUR_ANY = Regex(DUR)
// «Длительность поездки 39:06 v» — время с галочкой справа; часы в статус-баре идут без неё.
private val DUR_ROW = Regex("^" + DUR + """\s?[vV](?![A-Za-z])""")
private val KM = Regex("""(\d+(?:[.,]\d+)?)\s*[kKкК][mMмМ]""")
private val TARIFFS = listOf(
    Regex("""[KkКк][OoОо0][MmМм]\S{0,2}[OoОо0][PpРр][TtТт]\s?\+""") to "Комфорт+",
    Regex("""[KkКк][OoОо0][MmМм]\S{0,2}[OoОо0][PpРр][TtТт]""") to "Комфорт",
    Regex("""[ЭE3][KkКк][OoОо0][HhНн][OoОо0][MmМм]""") to "Эконом",
)
// ponytail: «Наличные» не распознаются — нет образца скриншота; уточняется из отчёта парка или вручную.
private val PAYMENTS = listOf(
    Regex("""[B5Б6][eе][3sзS][HhНн]""") to "Безналичные",
    Regex("""[KkКк][OoОо0][pрPР][nпNП][OoОо0][pрPР][aаAА]""") to "Корпоративный",
)

private fun kop(s: String): Long = if (s == "O") 0 else (s.replace(Regex(SP), "").replace(',', '.').toDouble() * 100).roundToLong()

fun parse(lines: List<String>): Parsed {
    val details = parseDetails(lines)
    val rows = lines.mapNotNull { l -> AMOUNT_LINE.find(l)?.let { kop(it.groupValues[1]) } }
    val marked = lines.flatMap { l -> AMOUNT.findAll(l).map { kop(it.groupValues[1]) } }
    val all = lines.flatMap { l -> NUM.findAll(TIME.replace(l, " ")).map { kop(it.value) } }
    // От самого строгого набора кандидатов к самому широкому; широкие принимаются только с контрольной суммой.
    val cost = checksum(rows) ?: checksum(marked) ?: checksum(all)
        ?: repaired(rows) ?: repaired(marked) ?: unchecked(rows)
    return Parsed(cost, details, unreadable = cost == null && rows.size >= 3)
}

/** Пять чисел подряд, где первое минус три следующих равно пятому. Минусы игнорируются — OCR их теряет. */
private fun checksum(n: List<Long>): Cost? {
    for (i in 0..n.size - 5) {
        val (a, b, c, d, t) = n.subList(i, i + 5)
        if (a > 0 && t > 0 && abs(a - b - c - d - t) <= EPS) return Cost(a, b, c, d, t, true)
    }
    return null
}

/**
 * OCR теряет запятую («-7,96 ₽» → «796»). Пробуем вернуть её в удержаниях и итоге; принимаем, только если
 * контрольная сумма сходится единственным способом. Такой заказ помечается repaired.
 */
private fun repaired(n: List<Long>): Cost? {
    fun variants(x: Long) = if (x >= 1000 && x % 100 == 0L) listOf(x, x / 10, x / 100) else listOf(x)
    val hits = buildList {
        for (i in 0..n.size - 5) {
            val (a, b, c, d, t) = n.subList(i, i + 5)
            for (b2 in variants(b)) for (c2 in variants(c)) for (d2 in variants(d)) for (t2 in variants(t))
                if (a > 0 && t2 > 0 && abs(a - b2 - c2 - d2 - t2) <= EPS) add(Cost(a, b2, c2, d2, t2, true, repaired = true))
        }
    }
    return hits.singleOrNull()
}

/** Суммы не сошлись и не чинятся (например, Яндекс показал 0 ₽ комиссии) — берём как есть, заказ уходит на проверку. */
private fun unchecked(n: List<Long>): Cost? {
    if (n.size < 5) return null
    val (a, b, c, d, t) = n.takeLast(5)
    return if (a > 0 && a >= t) Cost(a, b, c, d, t, false) else null
}

fun parseDetails(lines: List<String>): Details? {
    val text = lines.joinToString("\n")
    val number = ORDER_NO.find(text)?.value ?: return null
    val meters = KM.find(text)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()?.let { (it * 1000).toInt() }
    val tariff = TARIFFS.firstOrNull { it.first.containsMatchIn(text) }?.second
    if (meters == null && tariff == null) return null   // шестизначное число само по себе — ещё не экран деталей
    // Без галочки — последнее время на экране, если их хотя бы два (первое — часы статус-бара).
    val dur = (lines.firstNotNullOfOrNull { DUR_ROW.find(it.trim()) }
        ?: lines.flatMap { DUR_ANY.findAll(it) }.takeIf { it.size >= 2 }?.last())
        ?.destructured?.let { (h, m, sec) -> (h.toIntOrNull() ?: 0) * 3600 + m.toInt() * 60 + sec.toInt() }
    return Details(number, tariff, meters, dur, PAYMENTS.firstOrNull { it.first.containsMatchIn(text) }?.second)
}

// ---------- Склейка двух скриншотов в заказ ----------

/** completed — заказ, который этим скриншотом стал полным (есть и деньги, и детали). */
data class Ingest(val state: State, val completed: Order? = null)

fun Order.with(d: Details) = copy(
    number = number ?: d.number, tariff = tariff ?: d.tariff, payment = payment ?: d.payment,
    durationSec = durationSec ?: d.durationSec, meters = meters ?: d.meters,
)

/**
 * Скриншот «живой», если от предыдущего скриншота (или начала смены) прошло не меньше длительности поездки.
 * Иначе заказ загружен задним числом: его реальное время неизвестно, и в расчёты по времени суток он не идёт.
 * Пачка определяется целиком: предыдущий заказ, снятый вплотную, тоже теряет время.
 */
fun State.retimed(id: Long): State {
    val o = orders.first { it.id == id }
    val shift = shifts.first { it.id == o.shiftId }
    val shot = o.shotAt ?: return this
    val prev = orders.filter { it.shiftId == o.shiftId && it.id != o.id && it.shotAt != null && it.shotAt <= shot }.maxByOrNull { it.shotAt!! }
    val ref = prev?.shotAt ?: shift.start
    val dur = o.durationSec
    val live = dur == null || shot - ref >= (dur - LIVE_SLACK_SEC) * 1000L
    return copy(orders = orders.map {
        when {
            it.id == o.id -> if (live) o.copy(endAt = shot, timeSource = TimeSource.SCREENSHOT) else o.copy(endAt = null, timeSource = TimeSource.UNKNOWN)
            !live && prev != null && it.id == prev.id && it.timeSource == TimeSource.SCREENSHOT -> it.copy(endAt = null, timeSource = TimeSource.UNKNOWN)
            else -> it
        }
    })
}

fun State.ingest(shiftId: Long, p: Parsed, shotAt: Long, newId: () -> Long): Ingest {
    val c = p.cost
    val d = p.details
    val mine = orders.filter { it.shiftId == shiftId }
    fun done(s: State, id: Long) = s.retimed(id).let { r -> Ingest(r, r.orders.first { it.id == id }.takeIf { it.hasDetails }) }

    // Заказ с таким номером уже есть — обновляем его, а не создаём второй.
    if (d != null) orders.firstOrNull { it.number == d.number }?.let { known ->
        // Экран стоимости того же заказа мог прийти секундами раньше и уже лежит без деталей.
        val pending = mine.filter { it.id != known.id && !it.hasDetails && it.shotAt != null && abs(shotAt - it.shotAt) <= PAIR_MS }.maxByOrNull { it.shotAt!! }
        var os = orders.map { if (it.id == known.id) it.with(d) else it }
        if (pending != null) {
            if (pending.fare == known.fare && pending.payout == known.payout) os = os.filter { it.id != pending.id }   // повторный скриншот — дубль не нужен
            else if (pending.checked && !known.checked && !known.edited) os = os.filter { it.id != pending.id }.map {   // прежние суммы не сходились — берём проверенные
                if (it.id == known.id) it.copy(fare = pending.fare, service = pending.service, park = pending.park, other = pending.other, payout = pending.payout, checked = true, repaired = pending.repaired) else it
            }
        }
        return Ingest(copy(orders = os, recent = known.id to shotAt))
    }
    if (c != null) {
        // Детали уже записанного заказа пришли только что, а следом — его же экран стоимости.
        recent?.takeIf { abs(shotAt - it.second) <= PAIR_MS }?.let { (rid, _) ->
            if (orders.any { it.id == rid && it.fare == c.fare && it.payout == c.total }) return Ingest(this)
        }
        val dup = mine.firstOrNull { it.fare == c.fare && it.payout == c.total && it.shotAt != null && abs(shotAt - it.shotAt) <= PAIR_MS }
        if (dup == null) {
            val held = loose.filter { it.shiftId == shiftId && abs(shotAt - it.at) <= PAIR_MS }.maxByOrNull { it.at }
            val det = d ?: held?.d
            val o = Order(
                id = newId(), shiftId = shiftId, fare = c.fare, service = c.service, park = c.park, other = c.other, payout = c.total,
                shotAt = shotAt, checked = c.checked, repaired = c.repaired,
            ).let { if (det != null) it.with(det) else it }
            return done(copy(orders = orders + o, loose = loose.filter { it.id != held?.id }), o.id)
        }
        if (d == null || dup.hasDetails) return Ingest(this)
        return done(copy(orders = orders.map { if (it.id == dup.id) it.with(d) else it }), dup.id)
    }
    if (d == null) return Ingest(this)
    // Только детали: пара — заказ без деталей, снятый только что. Иначе откладываем, а не клеим к произвольному заказу.
    val target = mine.filter { !it.hasDetails && it.shotAt != null && abs(shotAt - it.shotAt) <= PAIR_MS }.maxByOrNull { it.shotAt!! }
    if (target == null) {
        if (loose.any { it.d.number == d.number }) return Ingest(this)
        return Ingest(copy(loose = loose + Loose(newId(), shiftId, shotAt, d)))
    }
    return done(copy(orders = orders.map { if (it.id == target.id) it.with(d) else it }), target.id)
}
