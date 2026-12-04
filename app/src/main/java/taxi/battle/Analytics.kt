package taxi.battle

import kotlin.math.max
import kotlin.math.min

// Чистые функции над State. Экран, Telegram и экспорт показывают один и тот же результат.

data class ShiftStats(
    val orders: Int,
    val waiting: Int,           // заказы без деталей («Ожидает данных»)
    val toCheck: Int,           // арифметика не сошлась
    val gross: Long,            // валовая выручка: оплата пассажиров
    val income: Long,           // доход после удержаний: выплаты + чаевые + прочие доходы
    val extraIncome: Long,
    val service: Long, val park: Long, val other: Long,
    val fuel: Long, val fuelActual: Boolean,
    val buyCost: Long, val otherCosts: Long,
    val costs: Long,
    val net: Long,              // чистая прибыль
    val preliminary: Boolean,   // топливо ещё плановое или смена не закрыта
    val elapsedSec: Long, val breakSec: Long, val rideSec: Long, val outsideSec: Long,
    val timeSuspect: Boolean,   // поездок больше, чем длится смена: начало смены указано неверно
    val loadPct: Double?,
    val perHour: Long?,         // доход после удержаний за час всей смены — главный показатель
    val netPerHour: Long?,
    val perHourNoBreaks: Long?,
    val perRideHour: Long?,     // за час с пассажиром — не путать с perHour
    val ordersPerHour: Double?,
    val avgCheck: Long?, val avgPayout: Long?,
    val avgDurationSec: Int?, val avgMeters: Int?,
    val meters: Long, val perKm: Long?,
    val odoKm: Int?, val idleKm: Int?, val paidKmPct: Double?, val netPerOdoKm: Long?,
    val servicePct: Double?, val parkPct: Double?, val otherPct: Double?, val totalPct: Double?,
)

fun State.stats(shift: Shift, now: Long): ShiftStats {
    val os = ordersOf(shift)
    val es = entriesOf(shift)
    val endT = shift.end ?: now
    val elapsed = max(0L, (endT - shift.start) / 1000)
    val breakSec = shift.breaks.sumOf { max(0L, min(it.to ?: endT, endT) - it.from) / 1000 }
    val ride = os.sumOf { (it.durationSec ?: 0).toLong() }
    val gross = os.sumOf { it.fare }
    val extra = es.filter { it.income }.sumOf { it.amount }
    val income = os.sumOf { it.income } + extra
    val fuelEntries = es.filter { !it.income && it.kind == FUEL }
    val fuel = if (fuelEntries.isNotEmpty()) fuelEntries.sumOf { it.amount } else shift.plannedFuel
    val buy = if (shift.bought) shift.buyCost else 0L
    val otherCosts = es.filter { !it.income && it.kind != FUEL }.sumOf { it.amount }
    val costs = fuel + buy + otherCosts
    val net = income - costs
    val suspect = ride > elapsed
    val rateOk = !suspect && elapsed >= 60
    val meters = os.sumOf { (it.meters ?: 0).toLong() }
    val withDur = os.filter { it.durationSec != null }
    val withKm = os.filter { it.meters != null }
    val odoKm = if (shift.odoStart != null && shift.odoEnd != null && shift.odoEnd >= shift.odoStart) shift.odoEnd - shift.odoStart else null
    val service = os.sumOf { it.service }; val park = os.sumOf { it.park }; val other = os.sumOf { it.other }
    return ShiftStats(
        orders = os.size, waiting = os.count { !it.hasDetails }, toCheck = os.count { !it.checked },
        gross = gross, income = income, extraIncome = extra,
        service = service, park = park, other = other,
        fuel = fuel, fuelActual = fuelEntries.isNotEmpty(), buyCost = buy, otherCosts = otherCosts, costs = costs,
        net = net, preliminary = fuelEntries.isEmpty() || shift.end == null,
        elapsedSec = elapsed, breakSec = breakSec, rideSec = ride, outsideSec = max(0L, elapsed - ride),
        timeSuspect = suspect,
        loadPct = if (rateOk) ride * 100.0 / elapsed else null,
        perHour = if (rateOk) divR(income * 3600, elapsed) else null,
        netPerHour = if (rateOk) divR(net * 3600, elapsed) else null,
        perHourNoBreaks = if (rateOk && elapsed - breakSec >= 60) divR(income * 3600, elapsed - breakSec) else null,
        perRideHour = if (ride > 0) divR(os.filter { it.durationSec != null }.sumOf { it.income } * 3600, ride) else null,
        ordersPerHour = if (rateOk) os.size * 3600.0 / elapsed else null,
        avgCheck = if (os.isNotEmpty()) gross / os.size else null,
        avgPayout = if (os.isNotEmpty()) os.sumOf { it.income } / os.size else null,
        avgDurationSec = if (withDur.isNotEmpty()) (ride / withDur.size).toInt() else null,
        avgMeters = if (withKm.isNotEmpty()) (meters / withKm.size).toInt() else null,
        meters = meters,
        perKm = if (meters > 0) divR(withKm.sumOf { it.income } * 1000, meters) else null,
        odoKm = odoKm,
        idleKm = odoKm?.let { max(0, it - (meters / 1000).toInt()) },
        paidKmPct = odoKm?.takeIf { it > 0 }?.let { meters / 10.0 / it },
        netPerOdoKm = odoKm?.takeIf { it > 0 }?.let { net / it },
        servicePct = pctOf(service, gross), parkPct = pctOf(park, gross), otherPct = pctOf(other, gross),
        totalPct = pctOf(gross - os.sumOf { it.payout }, gross),
    )
}

// ---------- История и норма ----------

/** Завершённые смены до данной, пригодные для нормы и сравнений. */
fun State.comparable(shift: Shift): List<Shift> = shifts.filter {
    it.id != shift.id && it.end != null && it.start < shift.start && it.end - it.start >= COMPARABLE_MS
}

/** Сначала такие же (машина и день/ночь); если их меньше трёх — все сопоставимые. */
fun State.peers(shift: Shift): List<Shift> {
    val all = comparable(shift)
    val same = all.filter { it.car == shift.car && it.isNight(settings) == shift.isNight(settings) }
    return if (same.size >= 3) same else all
}

/** Историческая норма: средняя чистая прибыль сопоставимых смен и их число. */
fun State.histNorm(shift: Shift): Pair<Long, Int>? =
    peers(shift).takeIf { it.isNotEmpty() }?.let { ps -> ps.sumOf { stats(it, it.end!!).net } / ps.size to ps.size }

fun State.avgNet(filter: (Shift) -> Boolean): Pair<Long, Int>? =
    shifts.filter { it.end != null && it.end - it.start >= COMPARABLE_MS && filter(it) }
        .takeIf { it.isNotEmpty() }?.let { ps -> ps.sumOf { stats(it, it.end!!).net } / ps.size to ps.size }

// ---------- Сравнение на одинаковом времени с начала смены ----------

data class Compare(val n: Int, val elapsedSec: Long, val income: Long, val avgIncome: Long, val diff: Long, val pct: Double?, val avgOrders: Double, val avgLoadPct: Double?, val avgPayout: Long?)

/** Доход смены за первые [ms] миллисекунд — только заказы с известным временем. */
fun State.incomeAt(shift: Shift, ms: Long) = ordersOf(shift).filter { it.endAt != null && it.endAt <= shift.start + ms }.sumOf { it.income }

/**
 * У смен из отчёта парка начало — подача первого заказа, поэтому их кривая не включает ожидание первого заказа
 * и выглядит немного лучше настоящей.
 */
fun State.compare(shift: Shift, now: Long): Compare? {
    val ms = (shift.end ?: now) - shift.start
    val ps = peers(shift).filter { it.end!! - it.start >= ms }
    if (ps.isEmpty() || ms < 30 * 60_000) return null
    val avg = ps.sumOf { incomeAt(it, ms) } / ps.size
    val mine = stats(shift, now).income
    val their = ps.map { p -> ordersOf(p).filter { it.endAt != null && it.endAt <= p.start + ms } }
    val ride = their.sumOf { os -> os.sumOf { (it.durationSec ?: 0).toLong() } }
    val cnt = their.sumOf { it.size }
    return Compare(
        n = ps.size, elapsedSec = ms / 1000, income = mine, avgIncome = avg, diff = mine - avg, pct = if (avg > 0) (mine - avg) * 100.0 / avg else null,
        avgOrders = cnt.toDouble() / ps.size, avgLoadPct = ride * 100.0 / (ms / 1000 * ps.size),
        avgPayout = if (cnt > 0) their.sumOf { os -> os.sumOf { it.income } } / cnt else null,
    )
}

/** Накопительный доход по шагам в 30 минут: (часы от начала, копейки). */
fun State.curve(shift: Shift, untilMs: Long): List<Pair<Float, Long>> =
    (0..(untilMs / (HOUR / 2)).toInt()).map { i -> i / 2f to incomeAt(shift, i * (HOUR / 2)) }

/** Средняя кривая прошлых смен; в каждой точке — только смены, которые ещё шли. */
fun State.avgCurve(shift: Shift, untilMs: Long): List<Pair<Float, Long>> {
    val ps = peers(shift)
    return (0..(untilMs / (HOUR / 2)).toInt()).mapNotNull { i ->
        val ms = i * (HOUR / 2)
        val alive = ps.filter { it.end!! - it.start >= ms }
        // Хвост, до которого дошла меньшая часть смен, не рисуем: среднее по двум-трём сменам там скачет.
        if (alive.size < maxOf(2, ps.size / 3)) null else i / 2f to alive.sumOf { incomeAt(it, ms) } / alive.size
    }
}

// ---------- Прогноз ----------

data class Forecast(
    val remainingSec: Long,
    val incomeAtEnd: Long,
    val netAtEnd: Long,
    val goalPct: Double,        // ожидаемое выполнение цели
    val leftToGoal: Long,       // сколько чистыми осталось до цели сейчас
    val needPerHour: Long?,     // требуемый доход после удержаний в час до конца смены
    val etaGoal: Long?,         // когда цель будет достигнута при текущем темпе
    val pessNet: Long?, val optNet: Long?, val scenarioN: Int,
    val onTrack: Boolean,
)

/** Прогноз не строится, пока смена короче 45 минут, заказов меньше двух или время смены не сходится. */
fun State.forecast(shift: Shift, now: Long): Forecast? {
    val st = stats(shift, now)
    val rate = st.perHour ?: return null
    if (shift.end == null && (st.elapsedSec < 45 * 60 || st.orders < 2)) return null
    val remaining = if (shift.end != null) 0L else max(0L, shift.plannedEnd - now) / 1000
    val incomeAtEnd = st.income + rate * remaining / 3600
    val netAtEnd = incomeAtEnd - st.costs
    val left = max(0L, shift.goal - st.net)
    // Сценарии: разброс часового дохода прошлых сопоставимых смен на оставшееся время.
    val rates = peers(shift).mapNotNull { stats(it, it.end!!).perHour }.sorted()
    fun q(p: Double) = rates[((rates.size - 1) * p).toInt()]
    return Forecast(
        remainingSec = remaining, incomeAtEnd = incomeAtEnd, netAtEnd = netAtEnd,
        goalPct = netAtEnd * 100.0 / shift.goal, leftToGoal = left,
        needPerHour = if (remaining > 0) left * 3600 / remaining else null,
        etaGoal = if (left == 0L) now else if (rate > 0) now + left * HOUR / rate else null,
        pessNet = if (rates.size >= 4) st.income + q(0.25) * remaining / 3600 - st.costs else null,
        optNet = if (rates.size >= 4) st.income + q(0.75) * remaining / 3600 - st.costs else null,
        scenarioN = rates.size,
        onTrack = netAtEnd >= shift.goal,
    )
}

// ---------- Тарифы ----------

data class TariffStat(
    val name: String, val orders: Int, val gross: Long, val income: Long, val avgCheck: Long,
    val avgDurationSec: Int?, val avgMeters: Int?, val perKm: Long?, val perRideHour: Long?,
    val deductedPct: Double?, val incomeShare: Double?, val rideShare: Double?,
)

fun tariffStats(orders: List<Order>): List<TariffStat> {
    val total = orders.sumOf { it.income }
    val totalRide = orders.sumOf { (it.durationSec ?: 0).toLong() }
    return orders.groupBy { it.tariff ?: "Не распознан" }.map { (name, os) ->
        val ride = os.sumOf { (it.durationSec ?: 0).toLong() }
        val m = os.sumOf { (it.meters ?: 0).toLong() }
        val gross = os.sumOf { it.fare }
        TariffStat(
            name = name, orders = os.size, gross = gross, income = os.sumOf { it.income }, avgCheck = gross / os.size,
            avgDurationSec = os.count { it.durationSec != null }.takeIf { it > 0 }?.let { (ride / it).toInt() },
            avgMeters = os.count { it.meters != null }.takeIf { it > 0 }?.let { (m / it).toInt() },
            perKm = if (m > 0) divR(os.filter { it.meters != null }.sumOf { it.income } * 1000, m) else null,
            perRideHour = if (ride > 0) divR(os.filter { it.durationSec != null }.sumOf { it.income } * 3600, ride) else null,
            deductedPct = pctOf(gross - os.sumOf { it.payout }, gross),
            incomeShare = pctOf(os.sumOf { it.income }, total), rideShare = pctOf(ride, totalRide),
        )
    }.sortedByDescending { it.income }
}

// ---------- Комиссии и сравнение режимов ----------

/** Режим заказа виден по комиссии парка: около 4,5% при купленной смене против 1% при обычной. */
fun Order.boughtMode(st: Settings) = fare > 0 && park * 100.0 / fare >= (st.parkBoughtPct + st.parkNormalPct) / 2

data class ModeRates(val servicePct: Double, val parkPct: Double, val n: Int)

/** Фактические средневзвешенные ставки по всем заказам режима. */
fun State.modeRates(bought: Boolean): ModeRates? {
    val os = orders.filter { it.checked && it.fare > 0 && it.boughtMode(settings) == bought }
    val gross = os.sumOf { it.fare }
    if (os.size < 10 || gross == 0L) return null
    return ModeRates(os.sumOf { it.service } * 100.0 / gross, os.sumOf { it.park } * 100.0 / gross, os.size)
}

data class ModeCompare(
    val actual: Long,           // фактически отдано сервису и парку (плюс покупка смены)
    val alt: Long,              // расчётно в другом режиме
    val saved: Long,            // > 0 — текущий режим выгоднее
    val breakEvenGross: Long?,  // выручка, с которой покупка смены окупается
    val n: Int,                 // по скольким заказам другого режима посчитаны ставки
)

/** Альтернативный сценарий расчётный: берутся средние фактические ставки другого режима из истории. */
fun State.modeCompare(shift: Shift): ModeCompare? {
    val normal = modeRates(false); val bought = modeRates(true)
    val altRates = (if (shift.bought) normal else bought) ?: return null
    // Заказы после окончания оплаченного периода идут по обычной комиссии в обоих сценариях — их не сравниваем.
    val os = ordersOf(shift).filter { it.fare > 0 && it.boughtMode(settings) == shift.bought }
    val gross = os.sumOf { it.fare }
    val actual = os.sumOf { it.service + it.park } + if (shift.bought) shift.buyCost else 0L
    val alt = (gross * (altRates.servicePct + altRates.parkPct) / 100).toLong() + if (shift.bought) 0L else settings.buyCost
    val delta = if (normal != null && bought != null) (normal.servicePct + normal.parkPct) - (bought.servicePct + bought.parkPct) else null
    return ModeCompare(actual, alt, alt - actual, delta?.takeIf { it > 0 }?.let { (settings.buyCost * 100 / it).toLong() }, altRates.n)
}

// ---------- Время суток ----------

data class Bucket(val idx: Int, val workedSec: Long, val rideSec: Long, val income: Long, val orders: Int) {
    val perHour get() = if (workedSec >= 1800) income * 3600 / workedSec else null   // меньше получаса работы — не показатель
    val loadPct get() = if (workedSec > 0) rideSec * 100.0 / workedSec else null
}

private inline fun slices(from: Long, to: Long, f: (bucket: Int, sec: Long) -> Unit) {
    var t = from
    while (t < to) {
        val next = min(to, ((t + MSK_OFFSET) / (3 * HOUR) + 1) * 3 * HOUR - MSK_OFFSET)
        f(bucketOf(t), (next - t) / 1000)
        t = next
    }
}

/** Только интервалы, где водитель работал. [type]: null — все дни, иначе dayType начала смены. */
fun State.buckets(type: Int?, now: Long): List<Bucket> {
    val worked = LongArray(8); val ride = LongArray(8); val income = LongArray(8); val count = IntArray(8)
    for (s in shifts) {
        if (type != null && dayType(s.start) != type) continue
        val end = s.end ?: now
        slices(s.start, end) { b, sec -> worked[b] += sec }
        for (br in s.breaks) slices(br.from, min(br.to ?: end, end)) { b, sec -> worked[b] -= sec }
        for (o in ordersOf(s)) {
            val e = o.endAt ?: continue
            income[bucketOf(e)] += o.income
            count[bucketOf(e)]++
            o.startAt?.let { st -> slices(st, e) { b, sec -> ride[b] += sec } }
        }
    }
    return (0..7).map { Bucket(it, max(0L, worked[it]), ride[it], income[it], count[it]) }
}

// ---------- Аналитический комментарий ----------

/** Правила поверх посчитанных показателей. Без советов, куда ехать и что принимать. */
fun State.comment(shift: Shift, now: Long, before: ShiftStats?): String {
    val st = stats(shift, now)
    if (st.timeSuspect) return "🟡 Поездок больше, чем длится смена: поправьте время начала — темп и прогноз пока не считаются."
    val fc = forecast(shift, now)
    val cmp = compare(shift, now)
    val parts = mutableListOf<String>()
    var mark = "🟡"

    if (cmp?.pct != null && cmp.n >= 3) {
        val p = cmp.pct
        mark = if (p >= 5) "🟢" else if (p <= -5) "🔴" else "🟡"
        parts += when {
            p >= 5 -> "Темп выше среднего по ${cmp.n} прошлым сменам: +${rub(cmp.diff)} (${pct1(p)}) за первые ${hm(cmp.elapsedSec)}."
            p <= -5 -> "Смена отстаёт от среднего по ${cmp.n} прошлым сменам: ${rub(cmp.diff)} (${pct1(p)}) за первые ${hm(cmp.elapsedSec)}."
            else -> "Идём вровень со средним по ${cmp.n} прошлым сменам."
        }
        // Причина: что отклонилось сильнее — чек или загрузка.
        val load = st.loadPct; val hl = cmp.avgLoadPct; val pay = st.avgPayout; val hp = cmp.avgPayout
        if (load != null && hl != null && pay != null && hp != null && hp > 0 && hl > 0) {
            val dLoad = (load - hl) / hl; val dPay = (pay - hp).toDouble() / hp
            // Причиной называем только показатель, который отклонился в ту же сторону, что и доход.
            if (p <= -5) {
                if (dLoad < dPay && dLoad < -0.03) parts += "Средняя выплата за заказ ${if (dPay >= -0.05) "не снизилась" else "тоже ниже обычной"}; основная причина — паузы между поездками: загрузка ${pct1(load)} против обычных ${pct1(hl)}."
                else if (dPay < -0.03) parts += "Загрузка ${pct1(load)} при обычных ${pct1(hl)}; причина — меньше выплата за заказ: ${rub(pay)} против ${rub(hp)}."
            }
            if (p >= 5) {
                if (dLoad > dPay && dLoad > 0.03) parts += "Главный вклад — плотная загрузка: ${pct1(load)} против обычных ${pct1(hl)}."
                else if (dPay > 0.03) parts += "Главный вклад — выплата за заказ: ${rub(pay)} против обычных ${rub(hp)}."
            }
        }
    }
    val was = before?.perHour; val nowRate = st.perHour
    if (was != null && nowRate != null && was > 0) {
        val d = (nowRate - was) * 100.0 / was
        if (d <= -5) parts += "Средний доход в час снизился с ${rub(was)} до ${rub(nowRate)} (${pct1(d)}): перед последним заказом была длинная пауза."
        if (d >= 5) parts += "Последний заказ поднял средний доход в час с ${rub(was)} до ${rub(nowRate)}."
    }
    if (fc != null) {
        if (cmp == null) mark = if (fc.onTrack) "🟢" else if (fc.goalPct >= 85) "🟡" else "🔴"
        parts += when {
            shift.end != null -> if (fc.onTrack) "Цель закрыта на ${pct1(fc.goalPct)}." else "Цель не закрыта: недобор ${rub(shift.goal - fc.netAtEnd)}."
            fc.onTrack -> "При текущем темпе цель будет закрыта (${pct1(fc.goalPct)})."
            else -> "При текущем темпе ожидается недобор ${rub(shift.goal - fc.netAtEnd)} до цели."
        }
    } else if (parts.isEmpty()) parts += "Данных пока мало для оценки темпа."
    return "$mark " + parts.joinToString(" ")
}
