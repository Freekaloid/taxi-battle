package taxi.battle

import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.roundToLong

internal data class BotPage(val text: String, val buttons: List<Pair<String,String>>)
private val menu = listOf("Смена" to "shift", "Моя статистика" to "today")
private val periods = listOf("Сегодня" to "today","Неделя" to "week","Месяц" to "month","Завершённые" to "closed")
private fun cash(value: Long?) = value?.let(::rubK) ?: "—"
private fun distance(m: Long?) = m?.let { java.math.BigDecimal.valueOf(it,3).stripTrailingZeros().toPlainString().replace('.',',')+" км" } ?: "—"
private fun duration(s: Long?) = s?.takeIf { it>=0 }?.let { "%d:%02d:%02d".format(Locale.ROOT,it/3600,it/60%60,it%60) } ?: "—"
private fun safeTariff(value:String?) = value?.takeIf { it in listOf("Эконом","Комфорт","Комфорт+","Комфорт плюс","Бизнес","Business","Premier","Детский","Минивэн","Грузовой","Доставка","Курьер","Вместе","Межгород") } ?: "—"
private fun Order.pay() = finalPayout ?: income
internal fun orderPage(o: Order, details: Boolean=false): BotPage {
    val held=o.service+o.park+o.other
    val work=o.createdAt?.let { start -> o.endAt?.minus(start)?.takeIf { it>0 } }
    val text=buildString {
        appendLine("<b>${safeTariff(o.tariff)} · ${cash(o.pay())}</b> водителю")
        appendLine("Пассажир ${cash(o.fare)} · удержано ${cash(held)} (${pctOf(held,o.fare)?.let(::pct1) ?: "—"})")
        if(details) {
            appendLine("Цена ${cash(o.cardPrice)}")
            appendLine("Сервис всего ${cash(o.service)}")
            appendLine("  Комиссия Яндекса ${cash(o.serviceCommission)}, в ней НДС ${cash(o.vat)}")
            appendLine("  Доп. услуги ${cash(o.additionalServices)}")
            appendLine("  Режим дохода ${cash(o.confirmedModeFee)}")
            appendLine("Парк ${cash(o.park)} · прочие удержания ${cash(o.other)}, в них налог ${cash(o.tax)}")
            appendLine("Чаевые ${cash(o.tips)} · спрос ${cash(o.surge)}")
            appendLine("Экономия от лояльности ${cash(o.statedLoyaltySaving)}")
            appendLine("Создан ${o.createdAt?.let(::clockSec) ?: "—"} · принят ${o.recognized["Принят"]?.takeIf { it.matches(Regex("""\d\d:\d\d(:\d\d)?""")) } ?: "—"}")
            appendLine("Выехал ${o.departedAt?.let(::clockSec) ?: "—"} · прибыл ${o.arrivedAt?.let(::clockSec) ?: "—"}")
            appendLine("В пути ${o.pickedAt?.let(::clockSec) ?: "—"} · выполнен ${o.endAt?.let(::clockSec) ?: "—"}")
            appendLine("Подача ${duration(o.pickupSec)} · ожидание ${duration(o.waitSec)}")
        }
        appendLine("${distance(o.meters?.toLong())} · поездка ${duration(o.durationSec?.toLong())} · всего ${duration(work?.div(1000))}")
        val hourly=work?.let { (o.pay()*3600000.0/it).roundToLong() }
        val perKm=o.meters?.takeIf { it>0 }?.let { (o.pay()*1000.0/it).roundToLong() }
        append("${cash(hourly)}/ч с подачей и ожиданием · ${cash(perKm)}/км")
    }
    return BotPage(text,listOf(if(details) "Кратко" to "order:${o.id}" else "Подробнее" to "detail:${o.id}")+menu)
}

internal fun State.shiftPage(sh:Shift, now:Long, title:String="Смена"):BotPage {
    val s=stats(sh,now)
    val os=ordersOf(sh)
    fun total(values:List<Long?>,show:(Long?)->String):String {
        if(values.isEmpty()) return show(0)
        val known=values.filterNotNull()
        if(known.isEmpty()) return "—"
        return show(known.sum())+if(known.size==values.size) "" else " (частично)"
    }
    return BotPage(buildString {
        appendLine("<b>$title · ${dateIso(sh.start).take(16)}</b>")
        appendLine("${duration(s.elapsedSec)} · заказов ${s.orders} · ${total(os.map { it.meters?.toLong() },::distance)}")
        appendLine("Выручка ${cash(s.gross)} · удержано ${cash(s.service+s.park+s.other)}")
        appendLine("После удержаний <b>${cash(s.income)}</b> · чаевые по заказам ${total(os.map { it.tips },::cash)}")
        appendLine("Расходы ${cash(s.costs)} (топливо ${if(s.fuelActual) "факт" else "план"} ${cash(s.fuel)}, покупка смены ${cash(s.buyCost)}, прочие ${cash(s.otherCosts)})")
        appendLine("Результат после расходов <b>${cash(s.net)}</b>")
        appendLine("Средний чек ${cash(s.avgCheck)} · средняя выплата ${cash(s.avgPayout)}")
        append("Доход после удержаний за час ${cash(s.perHour)}")
    },menu)
}

internal fun State.botPage(action:String, now:Long):BotPage? {
    if(action=="shift") return active?.let { shiftPage(it,now) } ?: BotPage("Активной смены нет.",menu)
    if(action.startsWith("detail:") || action.startsWith("order:")) {
        val id=action.substringAfter(':').toLongOrNull() ?: return null
        return orders.singleOrNull { it.id==id }?.let { orderPage(it,action.startsWith("detail:")) } ?: BotPage("Заказ отсутствует в истории.",menu)
    }
    val title=periods.firstOrNull { it.second==action }?.first ?: return null
    val zone=ZoneOffset.ofHours(3)
    val day=Instant.ofEpochMilli(now).atOffset(zone).toLocalDate()
    val from=when(action) {
        "week" -> day.minusDays(day.dayOfWeek.value-1L)
        "month" -> day.withDayOfMonth(1)
        else -> day
    }.atStartOfDay().toInstant(zone).toEpochMilli()
    val selected=shifts.filter { if(action=="closed") it.end!=null else it.start in from..now }
    val base=active ?: shifts.maxByOrNull { it.start }
    val norm=base?.let { sh -> sh.histNorm?.let { it to sh.histNormN } ?: histNorm(sh) }
    val sums=selected.map { stats(it,now) }
    return BotPage(buildString {
        appendLine("<b>Моя статистика · $title</b>")
        appendLine("По началу смены (МСК) · смен ${sums.size} · заказов ${sums.sumOf { it.orders }}")
        appendLine("Выручка ${cash(sums.sumOf { it.gross })} · после удержаний ${cash(sums.sumOf { it.income })}")
        appendLine("После расходов ${cash(sums.sumOf { it.net })} (топливо по плану, если нет факта)")
        appendLine("Личная цель текущей смены ${cash(active?.goal)}")
        append("Историческая норма за смену: "+(norm?.let { "${cash(it.first)} по ${it.second} сопоставимым сменам" } ?: "недостаточно истории"))
    },periods + ("Смена" to "shift"))
}
