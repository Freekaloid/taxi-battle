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
        avgCheck = if (os.isNotEmpty()) divR(gross,os.size.toLong()) else null,
        avgPayout = if (os.isNotEmpty()) divR(os.sumOf { it.income },os.size.toLong()) else null,
        avgDurationSec = if (withDur.isNotEmpty()) (ride / withDur.size).toInt() else null,
        avgMeters = if (withKm.isNotEmpty()) (meters / withKm.size).toInt() else null,
        meters = meters,
        perKm = if (meters > 0) divR(withKm.sumOf { it.income } * 1000, meters) else null,
        odoKm = odoKm,
        idleKm = odoKm?.let { max(0, it - (meters / 1000).toInt()) },
        paidKmPct = odoKm?.takeIf { it > 0 }?.let { meters / 10.0 / it },
        netPerOdoKm = odoKm?.takeIf { it > 0 }?.let { net / it },
        servicePct = pctOf(service, gross), parkPct = pctOf(park, gross), otherPct = pctOf(other, gross),
        totalPct = pctOf(service + park + other, gross),
    )
}

// ---------- История и норма ----------

/** Завершённые смены до данной, пригодные для нормы и сравнений. */
fun State.comparable(shift: Shift): List<Shift> = shifts.filter {
    !it.test && it.id != shift.id && it.end != null && it.end <= shift.start && it.end - it.start >= COMPARABLE_MS
}

/** Сначала такие же (машина и день/ночь); если их меньше трёх — все сопоставимые. */
fun State.peers(shift: Shift): List<Shift> {
    val all = comparable(shift)
    val same = all.filter { it.car == shift.car && it.isNight(settings) == shift.isNight(settings) }
    return if (same.size >= 3) same else all
}

/** Историческая норма: средняя чистая прибыль сопоставимых смен и их число. */
fun State.histNorm(shift: Shift): Pair<Long, Int>? =
    comparable(shift).let { candidates ->
        val duration = (shift.end ?: shift.plannedEnd) - shift.start
        val similar = candidates.filter {
            it.isNight(settings) == shift.isNight(settings) && it.bought == shift.bought &&
                kotlin.math.abs((it.end!! - it.start) - duration) <= 2 * HOUR
        }
        val peers = if (similar.size >= 2) similar else peers(shift)
        peers.takeIf { it.size >= 2 }?.let { xs -> divR(xs.sumOf { stats(it,it.end!!).net },xs.size.toLong()) to xs.size }
    }

fun State.avgNet(filter: (Shift) -> Boolean): Pair<Long, Int>? =
    shifts.filter { it.end != null && it.end - it.start >= COMPARABLE_MS && filter(it) }
        .takeIf { it.isNotEmpty() }?.let { ps -> ps.sumOf { stats(it, it.end!!).net } / ps.size to ps.size }

/** Место смены среди завершённых смен от 6 часов: по чистой прибыли, по доходу в час и всего таких смен. */
data class Rank(val byNet: Int, val byRate: Int, val of: Int)

fun State.rank(shift: Shift): Rank? {
    val done = shifts.filter { it.end != null && it.end - it.start >= COMPARABLE_MS }
    if (done.none { it.id == shift.id } || done.size < 2) return null
    val st = done.associateWith { stats(it, it.end!!) }
    return Rank(
        done.sortedByDescending { st[it]!!.net }.indexOfFirst { it.id == shift.id } + 1,
        done.sortedByDescending { st[it]!!.perHour ?: 0 }.indexOfFirst { it.id == shift.id } + 1,
        done.size,
    )
}

// ---------- Неделя ----------

/** Понедельник 00:00 МСК той недели, в которую попадает [t]. */
fun weekStart(t: Long): Long = ((t + MSK_OFFSET) / DAY - mskDow(t)) * DAY - MSK_OFFSET

data class Week(
    val start: Long, val shifts: List<Shift>, val hours: Double, val orders: Int, val income: Long, val net: Long,
    val perHour: Long?, val goalsHit: Int,
    val byDay: List<Long?>,          // чистыми по дням пн…вс; null — смен не было
)

/** Завершённые смены, начавшиеся в неделе с понедельника [start]. */
fun State.week(start: Long): Week {
    val ss = shifts.filter { it.end != null && it.start >= start && it.start < start + 7 * DAY }
    val st = ss.associateWith { stats(it, it.end!!) }
    val sec = st.values.sumOf { it.elapsedSec }
    val income = st.values.sumOf { it.income }
    return Week(
        start, ss, sec / 3600.0, st.values.sumOf { it.orders }, income, st.values.sumOf { it.net },
        if (sec >= 3600) divR(income * 3600, sec) else null, ss.count { st[it]!!.net >= it.goal },
        (0..6).map { d -> ss.filter { mskDow(it.start) == d }.takeIf { it.isNotEmpty() }?.sumOf { st[it]!!.net } },
    )
}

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

// ---------- Паузы между заказами ----------

/**
 * Время без пассажира вокруг каждого заказа внутри смены, секунды. before — от конца прошлого заказа
 * (или начала смены) до начала этого; after — от конца этого до начала следующего.
 * Нужны известное время и длительность у обоих заказов; подтверждённые перерывы из паузы вычитаются.
 */
data class Gaps(val before: Map<Long, Long>, val after: Map<Long, Long>)

fun State.gaps(): Gaps {
    val before = HashMap<Long, Long>(); val after = HashMap<Long, Long>()
    for (sh in shifts) {
        val os = ordersOf(sh)
        var prevEnd: Long? = sh.start
        var prev: Order? = null
        for (o in os) {
            val st = o.startAt
            if (st != null && prevEnd != null && st >= prevEnd) {
                val gap = (st - prevEnd - breakOverlap(sh, prevEnd, st)) / 1000
                before[o.id] = gap
                if (prev != null) after[prev.id] = gap
            }
            prevEnd = o.endAt
            prev = o
        }
    }
    return Gaps(before, after)
}

private fun breakOverlap(sh: Shift, from: Long, to: Long): Long =
    sh.breaks.sumOf { b -> max(0L, min(b.to ?: to, to) - max(b.from, from)) }

// ---------- Заказы по длине поездки ----------

/** Границы предложены условно; меняются здесь. */
val LENGTHS = listOf("До 3 км" to 0..2_999, "3–7 км" to 3_000..6_999, "7–15 км" to 7_000..14_999, "15–30 км" to 15_000..29_999, "От 30 км" to 30_000..Int.MAX_VALUE)

data class LengthStat(
    val name: String, val orders: Int, val avgCheck: Long, val avgIncome: Long,
    val perKm: Long?, val perRideHour: Long?,
    val avgAfterSec: Long?, val afterN: Int,
    val perHourWithWait: Long?,   // доход за час поездки вместе с ожиданием следующего заказа
)

fun State.lengthStats(os: List<Order>, g: Gaps = gaps()): List<LengthStat> = LENGTHS.mapNotNull { (name, range) ->
    val xs = os.filter { it.meters != null && it.meters in range }
    if (xs.isEmpty()) return@mapNotNull null
    val m = xs.sumOf { it.meters!!.toLong() }
    val withDur = xs.filter { it.durationSec != null && it.durationSec > 0 }
    val ride = withDur.sumOf { it.durationSec!!.toLong() }
    val withAfter = withDur.filter { g.after[it.id] != null }
    val waitTotal = withAfter.sumOf { it.durationSec!!.toLong() + g.after[it.id]!! }
    LengthStat(
        name = name, orders = xs.size, avgCheck = xs.sumOf { it.fare } / xs.size, avgIncome = xs.sumOf { it.income } / xs.size,
        perKm = if (m > 0) divR(xs.sumOf { it.income } * 1000, m) else null,
        perRideHour = if (ride > 0) divR(withDur.sumOf { it.income } * 3600, ride) else null,
        avgAfterSec = if (withAfter.isNotEmpty()) withAfter.sumOf { g.after[it.id]!! } / withAfter.size else null, afterN = withAfter.size,
        perHourWithWait = if (waitTotal > 0) divR(withAfter.sumOf { it.income } * 3600, waitTotal) else null,
    )
}

// ---------- Разбор одного заказа ----------

data class OrderView(
    val perKm: Long?, val perRideHour: Long?, val gapBefore: Long?, val perHourWithGap: Long?,
    val deductedPct: Double?, val comment: String?,
)

/** Показатели заказа и короткий вывод в сравнении со средним по истории (только при 10+ заказах для сравнения). */
fun State.orderView(o: Order, g: Gaps, base: List<Order>): OrderView {
    val perKm = o.tripKmRate
    val perRide = o.rideRate
    val gap = g.before[o.id]
    val withGap = if (o.durationSec != null && gap != null && o.durationSec + gap > 0) divR(o.income * 3600, o.durationSec + gap) else null
    val ref = base.filter { it.id != o.id }
    val refM = ref.filter { it.meters != null }.let { xs -> xs.size to xs.sumOf { it.meters!!.toLong() } }
    val refKm = if (refM.first >= 10 && refM.second > 0) divR(ref.filter { it.meters != null }.sumOf { it.income } * 1000, refM.second) else null
    val refGaps = ref.mapNotNull { g.before[it.id] }
    val refGap = if (refGaps.size >= 10) refGaps.sorted()[refGaps.size / 2] else null   // медиана: одна долгая стоянка не искажает
    val parts = mutableListOf<String>()
    if (perKm != null && refKm != null && refKm > 0) {
        val d = (perKm - refKm) * 100.0 / refKm
        parts += when {
            d >= 10 -> "Километр выгоднее обычного на ${pct1(d)} (${rubK(perKm)} против ${rubK(refKm)})."
            d <= -10 -> "Километр дешевле обычного на ${pct1(-d)} (${rubK(perKm)} против ${rubK(refKm)})."
            else -> "Стоимость километра обычная."
        }
    }
    if (gap != null && refGap != null && gap >= 600 && gap >= refGap * 2 && perRide != null && withGap != null)
        parts += "Ожидание перед заказом ${hm(gap)} (обычно ${hm(refGap)}) снизило доход с ${rub(perRide)}/ч в поездке до ${rub(withGap)}/ч."
    return OrderView(perKm, perRide, gap, withGap, pctOf(o.held, o.fare), parts.joinToString(" ").ifEmpty { null })
}

// ---------- Детали из карточек Яндекс Про (автопилот) ----------

/**
 * Сводка по заказам, снятым автопилотом из раскрытой карточки. Считается только по ним: у остальных этих данных нет,
 * и подставлять ноль было бы неправдой. Проценты — средневзвешенные по стоимости заказов.
 */
data class CardStats(
    val n: Int, val fare: Long,
    val surge: Long, val surgeOrders: Int,                 // сумма повышенного спроса и сколько заказов с ним
    val commissionPct: Double?, val basePct: Double?,      // фактическая ставка Яндекса и без скидки за уровень
    val saving: Long,                                      // сэкономлено благодаря уровню лояльности
    val mode: Long?, val vat: Long,
    val loyaltyPts: Int,
    val pickupSec: Long?, val waitSec: Long?, val lateSec: Long?,   // средние: подача, ожидание пассажира, опоздание к подаче
    val idleSec: Long?, val idleN: Int,                             // среднее время без заказа между соседними заказами смены
) {
    val surgeShare get() = pctOf(surge, fare)
}

/** Без заказа: от «Выполнено» прошлого заказа смены до «Создан» следующего, секунды. Только когда оба сняты из карточки. */
fun idleGaps(os: List<Order>): List<Long> = os.filter { it.createdAt != null && it.endAt != null && it.timeSource == TimeSource.CARD }
    .groupBy { it.shiftId }.values.flatMap { xs ->
        xs.sortedBy { it.createdAt }.zipWithNext().mapNotNull { (a, b) -> ((b.createdAt!! - a.endAt!!) / 1000).takeIf { it in 0L..3L * 3600 } }
    }

fun cardStats(os: List<Order>): CardStats? {
    val xs = os.filter { it.hasCard }
    if (xs.isEmpty()) return null
    val withPct = xs.filter { it.commissionPct != null }
    val withBase = withPct.filter { it.commissionBasePct != null }
    fun wavg(ys: List<Order>, f: (Order) -> Double) = ys.sumOf { it.fare }.takeIf { it > 0 }?.let { total -> ys.sumOf { it.fare * f(it) } / total }
    return CardStats(
        n = xs.size, fare = xs.sumOf { it.fare },
        surge = xs.sumOf { it.surge ?: 0L }, surgeOrders = xs.count { (it.surge ?: 0L) > 0 },
        commissionPct = wavg(withPct) { it.commissionPct!! }, basePct = wavg(withBase) { it.commissionBasePct!! },
        saving = xs.sumOf { it.loyaltySaving ?: 0L }, mode = xs.mapNotNull { it.confirmedModeFee }.takeIf { it.isNotEmpty() }?.sum(), vat = xs.sumOf { it.vat ?: 0L },
        loyaltyPts = xs.sumOf { it.loyaltyPts ?: 0 },
        pickupSec = xs.mapNotNull { it.pickupSec }.takeIf { it.isNotEmpty() }?.average()?.toLong(),
        waitSec = xs.mapNotNull { it.waitSec }.takeIf { it.isNotEmpty() }?.average()?.toLong(),
        lateSec = xs.mapNotNull { it.lateSec }.takeIf { it.isNotEmpty() }?.average()?.toLong(),
        idleSec = idleGaps(os).takeIf { it.isNotEmpty() }?.average()?.toLong(), idleN = idleGaps(os).size,
    )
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

data class Bucket(val idx: Int, val workedSec: Long, val rideSec: Long, val income: Long, val orders: Int,
    val gross: Long = 0, val meters: Long? = null, val pickup: Long? = null, val wait: Long? = null,
    val observedHours: Boolean = true) {
    val avgCheck get() = rate(gross,1,orders.toLong())
    val perHour get() = if (observedHours && orders > 0 && workedSec >= 1800) income * 3600 / workedSec else null   // меньше получаса работы — не показатель
    val loadPct get() = if (observedHours && workedSec > 0) rideSec * 100.0 / workedSec else null
}

/** Режет отрезок времени по границам трёхчасовых интервалов; [f] получает начало куска и его длину в секундах. */
private inline fun slices(from: Long, to: Long, f: (at: Long, sec: Long) -> Unit) {
    var t = from
    while (t < to) {
        val next = min(to, ((t + MSK_OFFSET) / (3 * HOUR) + 1) * 3 * HOUR - MSK_OFFSET)
        f(t, (next - t) / 1000)
        t = next
    }
}

/** Смена, у части заказов которой время неизвестно (загружены задним числом): её часы нельзя честно разложить по интервалам. */
fun State.hasUntimed(s: Shift) = orders.any { it.shiftId == s.id && it.endAt == null }

/** Сколько смен и заказов не попадает в разбивку по времени суток. */
fun State.untimed(type: Int?): Pair<Int, Int> {
    val ss = shifts.filter { (type == null || dayType(it.start) == type) && hasUntimed(it) }
    return ss.size to ss.sumOf { s -> orders.count { it.shiftId == s.id && it.endAt == null } }
}

/**
 * Только интервалы, где водитель работал. [type]: null — все дни, иначе dayType начала смены.
 * Смены с заказами без времени пропускаются целиком: иначе их часы попали бы в интервалы без денег
 * и интервал выглядел бы убыточным, хотя заказы там были.
 */
fun State.buckets(type: Int?, now: Long): List<Bucket> = cells(type, now, 8) { bucketOf(it) }

/** Тепловая карта недели: 7 дней × 8 интервалов, индекс = день недели × 8 + интервал. День — календарный, по Москве. */
fun State.heat(now: Long): List<Bucket> = cells(null, now, 56) { mskDow(it) * 8 + bucketOf(it) }

private fun State.cells(type: Int?, now: Long, size: Int, key: (Long) -> Int): List<Bucket> {
    val worked = LongArray(size); val ride = LongArray(size); val income = LongArray(size); val count = IntArray(size)
    val inferredHours = BooleanArray(size)
    val receipts = List(size) { mutableListOf<Order>() }
    for (s in shifts) {
        if (type != null && dayType(s.start) != type) continue
        if (s.test || hasUntimed(s)) continue
        val end = s.end ?: now
        slices(s.start, end) { t, sec ->
            worked[key(t)] += sec
            if (s.imported) inferredHours[key(t)] = true
        }
        for (br in s.breaks) slices(br.from, min(br.to ?: end, end)) { t, sec -> worked[key(t)] -= sec }
        for (o in ordersOf(s)) {
            val e = o.endAt ?: continue
            income[key(e)] += o.income     // деньги — в интервал, где заказ завершился
            count[key(e)]++
            receipts[key(e)] += o
            if (s.imported) inferredHours[key(e)] = true
            o.startAt?.let { st -> slices(st, e) { t, sec -> ride[key(t)] += sec } }
        }
    }
    return receipts.mapIndexed { i, os ->
        fun mean(values: List<Long?>) = values.filterNotNull().takeIf { it.isNotEmpty() }?.let { divR(it.sum(),it.size.toLong()) }
        Bucket(i, max(0L, worked[i]), ride[i], income[i], count[i], os.sumOf { it.fare },
            completeSum(os.map { it.meters?.toLong() }),mean(os.map { it.pickupSec }),mean(os.map { it.waitSec }),!inferredHours[i])
    }
}

// ---------- Калькулятор покупки смены ----------

data class BuyCalc(val normalCost: Long, val boughtCost: Long, val breakEven: Long?) {
    /** > 0 — покупка выгоднее на столько. */
    val gain get() = normalCost - boughtCost
}

/**
 * Сравнение при одной и той же выручке: обычный режим — gross × normalPct; покупка — gross × boughtPct + стоимость.
 * Налог и топливо одинаковы в обоих режимах и в сравнение не входят. breakEven — выручка, с которой покупка окупается.
 */
fun buyCalc(gross: Long, normalPct: Double, boughtPct: Double, buyCost: Long): BuyCalc {
    val normal = Math.round(gross * normalPct / 100)
    val bought = Math.round(gross * boughtPct / 100) + buyCost
    val diff = normalPct - boughtPct
    return BuyCalc(normal, bought, if (diff > 0) Math.round(buyCost * 100 / diff) else null)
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
