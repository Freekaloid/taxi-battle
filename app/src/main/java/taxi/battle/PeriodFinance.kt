package taxi.battle

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

internal fun rate(amount: Long, scale: Long, denominator: Long?): Long? =
    denominator?.takeIf { it > 0 }?.let { divR(amount * scale, it) }

internal fun completeSum(values: List<Long?>): Long? =
    if (values.any { it == null || it < 0 }) null else values.filterNotNull().sum()

internal val Order.held get() = service + park + other
internal val Order.workSeconds get() = createdAt?.let { start -> endAt?.minus(start)?.takeIf { it > 0 }?.div(1000) }
internal val Order.workRate get() = rate(income,3600,workSeconds)
internal val Order.rideRate get() = rate(income,3600,durationSec?.toLong())
internal val Order.tripKmRate get() = rate(income,1000,meters?.toLong())

internal enum class FinancePeriod(val title: String, val key: String) {
    SHIFT("Текущая смена","shift"), TODAY("Сегодня","today"), YESTERDAY("Вчера","yesterday"),
    WEEK("Неделя","week"), MONTH("Месяц","month"), CUSTOM("Даты","custom"), ALL("Всё время","all");

    fun select(state: State, now: Long, first: LocalDate? = null, last: LocalDate? = null): List<Shift> {
        if (this == SHIFT) return listOfNotNull(state.active)
        if (this == ALL) return state.shifts
        val zone = ZoneOffset.ofHours(3)
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atOffset(zone).toLocalDate()
        val today = day(now)
        val start = when (this) {
            YESTERDAY -> today.minusDays(1)
            WEEK -> today.minusDays(today.dayOfWeek.value - 1L)
            MONTH -> today.withDayOfMonth(1)
            CUSTOM -> first ?: return emptyList()
            else -> today
        }
        val end = when (this) { CUSTOM -> last ?: return emptyList(); YESTERDAY -> start; else -> today }
        return state.shifts.filter { it.start <= now && day(it.start) in start..end }
    }
}

internal data class PeriodFinance(val shifts: List<ShiftStats>, val orders: List<Order>, val rent: Long?) {
    val gross = shifts.sumOf { it.gross }
    val payout = orders.sumOf { it.income }
    val held = shifts.sumOf { it.service + it.park + it.other }
    val elapsed = shifts.sumOf { it.elapsedSec }
    val costs = shifts.sumOf { it.costs }
    val net = shifts.sumOf { it.net }
    val work = completeSum(orders.map { it.workSeconds })
    val meters = completeSum(orders.map { it.meters?.toLong() })
    val odo = completeSum(shifts.map { it.odoKm?.toLong() })
    val hourly = if (shifts.any { it.timeSuspect } || elapsed < 60) null else rate(shifts.sumOf { it.income },3600,elapsed)
    val perWorkHour = rate(payout,3600,work)
    val perKm = rate(payout,1000,meters)
    val avgPay = rate(payout,1,orders.size.toLong())
    fun share(seconds: List<Long?>) = completeSum(seconds)?.takeIf { it <= elapsed && shifts.none { sh -> sh.timeSuspect } }?.let { pctOf(it,elapsed) }
    fun rows(): List<Pair<String,String>> {
        fun money(v: Long?) = v?.let(::rubK) ?: "—"
        fun time(v: Long?) = v?.let(::hm) ?: "—"
        fun percent(v: Double?) = v?.let(::pct1) ?: "—"
        val gaps = idleGaps(orders)
        return listOf(
            "Смены / заказы" to "${shifts.size} / ${orders.size}",
            "Время смен / заказов" to "${time(elapsed)} / ${time(work)}",
            "Оплата пассажиров / удержания" to "${money(gross)} / ${money(held)}",
            "Выплаты заказов / прочие поступления" to "${money(payout)} / ${money(shifts.sumOf { it.extraIncome })}",
            "Учтённые расходы" to money(costs),
            "Топливо по факту / по плану" to "${money(shifts.filter { it.fuelActual }.sumOf { it.fuel })} / ${money(shifts.filterNot { it.fuelActual }.sumOf { it.fuel })}",
            "Покупка смен / прочие расходы" to "${money(shifts.sumOf { it.buyCost })} / ${money(shifts.sumOf { it.otherCosts })}",
            "В составе прочих: фактическая аренда" to money(rent),
            "После учтённых расходов" to money(net),
            "Средний чек / выплата" to "${money(rate(gross,1,orders.size.toLong()))} / ${money(avgPay)}",
            "Доход за час смены / выплата за час заказа" to "${money(hourly)} / ${money(perWorkHour)}",
            "Пробег поездок / одометр" to "${meters?.let { km(it) } ?: "—"} / ${odo?.let { "$it км" } ?: "—"}",
            "Выплата за км поездок / результат за км смены" to "${money(perKm)} / ${money(rate(net,1,odo))}",
            "Доля смены: поездка / подача / ожидание" to listOf(orders.map { it.durationSec?.toLong() },orders.map { it.pickupSec },orders.map { it.waitSec }).joinToString(" / ") { percent(share(it)) },
            "Известные интервалы между заказами" to (gaps.takeIf { it.isNotEmpty() }?.let { "${time(it.sum())} · ${it.size} интервалов" } ?: "—"),
            "Заказов за час смены" to (elapsed.takeIf { it>=60 }?.let { "%.2f".format(java.util.Locale.forLanguageTag("ru"),orders.size*3600.0/it) } ?: "—")
        )
    }
}
internal fun State.finance(selected: List<Shift>, now: Long): PeriodFinance {
    val ids=selected.mapTo(mutableSetOf()) { it.id }
    val rents=entries.filter { it.shiftId in ids && !it.income && it.kind=="Аренда" }
    return PeriodFinance(selected.map { stats(it,now) }, orders.filter { it.shiftId in ids },rents.takeIf { it.isNotEmpty() }?.sumOf { it.amount })
}

internal fun Order.efficiencyLine(): String {
    fun ratio(amount:Long?) = amount?.let { pctOf(it,fare) }?.let(::pct1) ?: "—"
    fun fee(amount:Long?) = (amount?.let(::rubK) ?: "—") + " (" + ratio(amount) + ")"
    return "Яндекс ${fee(serviceCommission)} · доп. услуги ${fee(additionalServices)} · парк ${fee(park)} · налог ${tax?.let(::rubK) ?: "—"}\n" +
        "За час поездки ${rideRate?.let(::rubK) ?: "—"} · за час с подачей и ожиданием ${workRate?.let(::rubK) ?: "—"} · полное время ${workSeconds?.let { "$it с" } ?: "—"}"
}
