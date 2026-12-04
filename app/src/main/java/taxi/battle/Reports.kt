package taxi.battle

import java.text.SimpleDateFormat
import java.util.Locale

// Тексты для Telegram (HTML-разметка), экспорт и импорт отчёта парка. Всё — чистые функции.

private fun Shift.title() = "СМЕНА " + (number?.let { "№$it" } ?: date(start))

private fun pctText(part: Long, whole: Long) = pctOf(part, whole)?.let { " (${pct(it)})" } ?: ""

/** Блок «цель, норма, прогноз» — общий для отчёта по заказу и /status. */
private fun State.goalBlock(shift: Shift, now: Long): String {
    val st = stats(shift, now)
    val fc = forecast(shift, now)
    val cmp = compare(shift, now)
    return buildString {
        appendLine("🎯 <b>Цель и прогноз</b>")
        appendLine("Цель ${rub(shift.goal)}: ${pct1(st.net * 100.0 / shift.goal)} · осталось ${rub(maxOf(0L, shift.goal - st.net))}")
        shift.histNorm?.let { appendLine("Историческая норма ${rub(it)} (${shift.histNormN} смен): ${pct1(st.net * 100.0 / it)}") }
        if (fc != null && shift.end == null) {
            append("Прогноз к ${clock(shift.plannedEnd)}: <b>${rub(fc.netAtEnd)}</b> чистыми (${pct1(fc.goalPct)})")
            appendLine(fc.needPerHour?.takeIf { !fc.onTrack }?.let { " · нужно ${rub(it)}/ч" } ?: "")
            if (fc.pessNet != null && fc.optNet != null)
                appendLine("Сценарии: ${rub(fc.pessNet)} – ${rub(fc.optNet)}" + if (fc.scenarioN < 10) " (условно, по ${fc.scenarioN} сменам)" else " (по ${fc.scenarioN} сменам)")
            fc.etaGoal?.takeIf { it > now && it <= shift.plannedEnd }?.let { appendLine("Цель при этом темпе — к ${clock(it)}") }
        } else if (shift.end == null) appendLine("Прогноз появится после 45 минут смены и двух заказов.")
        if (cmp?.pct != null) appendLine("За первые ${hm(cmp.elapsedSec)}: ${if (cmp.diff >= 0) "+" else ""}${rub(cmp.diff)} (${pct1(cmp.pct)}) к среднему по ${cmp.n} сменам")
    }.trimEnd()
}

private fun State.shiftBlock(shift: Shift, now: Long): String {
    val st = stats(shift, now)
    return buildString {
        appendLine("📊 <b>Итог смены</b>")
        appendLine("На линии: ${hm(st.elapsedSec)} · Заказов: ${st.orders}" + if (st.waiting > 0) " (ждут данных: ${st.waiting})" else "")
        appendLine("Выручка: ${rub(st.gross)} · После удержаний: ${rubK(st.income)}")
        appendLine("Чистыми: <b>${rub(st.net)}</b>" + (if (st.preliminary) " (предварительно)" else "") + " · С пассажирами: ${km(st.meters)}")
        st.loadPct?.let { append("Загрузка: ${pct1(it)} · вне поездок ${hm(st.outsideSec)}") }
    }.trimEnd()
}

/** Одно сообщение на заказ — после того как пришли оба скриншота. [before] — показатели смены до этого заказа. */
fun State.orderReport(shift: Shift, o: Order, now: Long, before: ShiftStats?): String {
    val st = stats(shift, now)
    val os = ordersOf(shift)
    val idx = os.indexOfFirst { it.id == o.id } + 1
    val prevEnd = os.getOrNull(idx - 2)?.endAt ?: shift.start.takeIf { idx == 1 }
    return buildString {
        appendLine("🚕 <b>${shift.title()} | ЗАКАЗ №$idx" + (o.endAt?.let { " | ${clock(it)}" } ?: "") + "</b>")
        appendLine(listOfNotNull(o.tariff, o.number?.let { "№$it" }, o.payment).joinToString(" · "))
        appendLine()
        appendLine("💰 <b>Экономика заказа</b>")
        appendLine("Стоимость: ${rubK(o.fare)}")
        appendLine("Яндекс: −${rubK(o.service)}${pctText(o.service, o.fare)}")
        appendLine("Парк: −${rubK(o.park)}${pctText(o.park, o.fare)}")
        appendLine("Другие удержания: −${rubK(o.other)}${pctText(o.other, o.fare)}")
        appendLine("Получено: <b>${rubK(o.payout)}</b>${pctText(o.fare - o.payout, o.fare).replace("(", "(удержано ")}")
        if (!o.checked) appendLine("⚠️ Суммы на экране не сходятся — проверьте заказ.")
        if (o.repaired) appendLine("ℹ️ Запятая в сумме восстановлена распознаванием.")
        appendLine()
        appendLine("⏱ <b>Поездка</b>")
        appendLine(listOfNotNull(o.durationSec?.let { "Длительность: ${mmss(it)}" }, o.meters?.let { "Пробег: ${km(it.toLong())}" }).joinToString(" · ").ifEmpty { "Данных о поездке нет" })
        val perKm = o.meters?.takeIf { it > 0 }?.let { divR(o.income * 1000, it.toLong()) }
        val perH = o.durationSec?.takeIf { it > 0 }?.let { divR(o.income * 3600, it.toLong()) }
        if (perKm != null || perH != null) appendLine(listOfNotNull(perKm?.let { "За км: ${rubK(it)}" }, perH?.let { "За час поездки: ${rub(it)}" }).joinToString(" · "))
        if (o.endAt != null && prevEnd != null && o.durationSec != null) {
            val gap = (o.endAt - prevEnd) / 1000
            appendLine("С прошлого заказа прошло ${hm(gap)}, из них поездка — ${hm(o.durationSec)}")
        } else if (o.endAt == null) appendLine("Время заказа неизвестно: загружен задним числом.")
        appendLine()
        appendLine(shiftBlock(shift, now))
        appendLine()
        appendLine(goalBlock(shift, now))
        appendLine()
        appendLine(comment(shift, now, before))
        appendLine()
        val fc = forecast(shift, now)
        append("<b>В час: ${st.perHour?.let { rub(it) } ?: "—"} · Заработано: ${rubK(st.income)} · Прогноз цели: ${fc?.let { pct1(it.goalPct) } ?: "—"}</b>")
    }
}

/** Сводка после загрузки пачки старых заказов — вместо десятка промежуточных сообщений. */
fun State.batchReport(shift: Shift, added: Int, now: Long): String =
    "📥 <b>${shift.title()}: загружено заказов задним числом — $added</b>\n\n" + statusReport(shift, now)

fun State.statusReport(shift: Shift, now: Long): String {
    val st = stats(shift, now)
    return buildString {
        appendLine("🚕 <b>${shift.title()}</b> · ${shift.car} · " + if (shift.bought) "купленная" else "с комиссией")
        appendLine("Начало ${clock(shift.start)}" + (shift.end?.let { " · конец ${clock(it)}" } ?: " · план до ${clock(shift.plannedEnd)}"))
        appendLine()
        appendLine(shiftBlock(shift, now))
        appendLine()
        appendLine(goalBlock(shift, now))
        appendLine()
        appendLine(comment(shift, now, null))
        appendLine()
        append("<b>В час: ${st.perHour?.let { rub(it) } ?: "—"} · Заработано: ${rubK(st.income)} · Прогноз цели: ${forecast(shift, now)?.let { pct1(it.goalPct) } ?: "—"}</b>")
    }
}

/** Развёрнутый отчёт после завершения смены. */
fun State.finalReport(shift: Shift): String {
    val now = shift.end ?: return statusReport(shift, System.currentTimeMillis())
    val st = stats(shift, now)
    val os = ordersOf(shift)
    val mine = copy(shifts = listOf(shift)).buckets(null, now).filter { it.perHour != null }
    val done = shifts.filter { it.end != null && it.end - it.start >= COMPARABLE_MS }
    val byNet = done.sortedByDescending { stats(it, it.end!!).net }.indexOfFirst { it.id == shift.id } + 1
    val byRate = done.sortedByDescending { stats(it, it.end!!).perHour ?: 0 }.indexOfFirst { it.id == shift.id } + 1
    val mc = modeCompare(shift)
    return buildString {
        appendLine("🏁 <b>${shift.title()} ЗАВЕРШЕНА</b>")
        appendLine("${shift.car} · ${date(shift.start)} · " + if (shift.bought) "купленная смена" else "с комиссией")
        appendLine("${clock(shift.start)} – ${clock(now)} · ${hm(st.elapsedSec)}" + if (st.breakSec > 0) " · перерывы ${hm(st.breakSec)}" else "")
        appendLine()
        appendLine("💰 <b>Деньги</b>")
        appendLine("Заказов: ${st.orders} · Выручка: ${rub(st.gross)}")
        appendLine("Яндекс: −${rubK(st.service)}${pctText(st.service, st.gross)}")
        appendLine("Парк: −${rubK(st.park)}${pctText(st.park, st.gross)}")
        appendLine("Другие удержания: −${rubK(st.other)}${pctText(st.other, st.gross)}")
        if (st.extraIncome > 0) appendLine("Прочие доходы: +${rubK(st.extraIncome)}")
        appendLine("После удержаний: <b>${rubK(st.income)}</b>")
        appendLine("Расходы: ${rub(st.costs)} — топливо ${rub(st.fuel)}" + (if (st.fuelActual) "" else " (план)") +
            (if (st.buyCost > 0) ", смена ${rub(st.buyCost)}" else "") + (if (st.otherCosts > 0) ", прочее ${rub(st.otherCosts)}" else ""))
        appendLine("Чистая прибыль: <b>${rub(st.net)}</b>" + (if (st.preliminary) " (предварительно)" else "") + (st.netPerHour?.let { " · ${rub(it)}/ч" } ?: ""))
        appendLine()
        appendLine("⏱ <b>Время и пробег</b>")
        appendLine("С пассажирами: ${hm(st.rideSec)} · вне поездок: ${hm(st.outsideSec)}" + (st.loadPct?.let { " · загрузка ${pct1(it)}" } ?: ""))
        appendLine("Пробег с пассажирами: ${km(st.meters)}" + (st.odoKm?.let { " · общий $it км · холостой ${st.idleKm} км" } ?: ""))
        st.perHour?.let { appendLine("Доход в час смены: ${rub(it)}" + (st.perRideHour?.let { r -> " · в час с пассажиром: ${rub(r)}" } ?: "")) }
        appendLine()
        appendLine("🚖 <b>Тарифы</b>")
        for (t in tariffStats(os)) appendLine("${t.name}: ${t.orders} зак. · ${rub(t.income)}" + (t.perRideHour?.let { " · ${rub(it)}/ч поездки" } ?: "") + (t.perKm?.let { " · ${rubK(it)}/км" } ?: ""))
        if (mine.size >= 2) {
            val best = mine.maxBy { it.perHour!! }; val worst = mine.minBy { it.perHour!! }
            appendLine()
            appendLine("🕐 Лучший интервал: ${BUCKETS[best.idx]} — ${rub(best.perHour!!)}/ч · слабый: ${BUCKETS[worst.idx]} — ${rub(worst.perHour!!)}/ч")
        }
        if (mc != null) {
            appendLine()
            appendLine("⚖️ <b>Режим комиссии</b> (расчётно, по ${mc.n} заказам другого режима)")
            appendLine("Отдано сервису и парку: ${rub(mc.actual)} · в другом режиме было бы ${rub(mc.alt)}")
            appendLine(if (mc.saved >= 0) "Экономия от выбранного режима: ${rub(mc.saved)}" else "Переплата за выбранный режим: ${rub(-mc.saved)}")
            mc.breakEvenGross?.let { appendLine("Покупка смены окупается с выручки ${rub(it)}") }
        }
        appendLine()
        appendLine(goalBlock(shift, now))
        if (byNet > 0) appendLine("Место среди ${done.size} смен: по чистой прибыли — $byNet, по доходу в час — $byRate")
        appendLine()
        append(comment(shift, now, null))
    }
}

fun State.historyReport(): String {
    val done = shifts.filter { it.end != null }.sortedByDescending { it.start }.take(10)
    if (done.isEmpty()) return "Завершённых смен пока нет."
    return "📚 <b>Последние смены</b>\n" + done.joinToString("\n") { s ->
        val st = stats(s, s.end!!)
        "${s.number?.let { "№$it " } ?: ""}${date(s.start)}: <b>${rub(st.net)}</b> чистыми · ${st.orders} зак. · ${hm(st.elapsedSec)}" + (st.perHour?.let { " · ${rub(it)}/ч" } ?: "")
    }
}

fun State.compareReport(now: Long): String {
    fun line(name: String, f: (Shift) -> Boolean) = avgNet(f)?.let { (v, n) -> "$name: ${rub(v)} чистыми ($n смен)" }
    val lines = listOfNotNull(
        line("Все смены") { true },
        line("Дневные") { !it.isNight(settings) }, line("Ночные") { it.isNight(settings) },
        line("С комиссией") { !it.bought }, line("Купленные") { it.bought },
        line("Будни") { !isWeekend(it.start) }, line("Выходные") { isWeekend(it.start) },
    )
    val cur = active?.let { s -> compare(s, now)?.let { c -> "\n\nТекущая смена за первые ${hm(c.elapsedSec)}: ${rub(c.income)} против средних ${rub(c.avgIncome)} по ${c.n} сменам" } } ?: ""
    return if (lines.isEmpty()) "Для сравнения нужны завершённые смены от 6 часов." else "⚖️ <b>Сравнение смен</b> (от 6 часов)\n" + lines.joinToString("\n") + cur
}

// ---------- Экспорт ----------

private fun csv(vararg v: Any?) = v.joinToString(";") { (it ?: "").toString().replace(';', ',').replace('\n', ' ') }
private fun money(k: Long) = String.format(Locale.ROOT, "%.2f", k / 100.0)

fun State.ordersCsv() = (listOf("id;shift_id;shift_number;car;number;end_at_msk;time_source;tariff;payment;fare;service;park;other;payout;tips;duration_sec;meters;checked;repaired;edited;source") +
    orders.sortedBy { it.sortKey }.map { o ->
        val s = shifts.firstOrNull { it.id == o.shiftId }
        csv(o.id, o.shiftId, s?.number, s?.car, o.number, o.endAt?.let { dateIso(it) }, o.timeSource, o.tariff, o.payment, money(o.fare), money(o.service), money(o.park), money(o.other),
            money(o.payout), money(o.tips), o.durationSec, o.meters, o.checked, o.repaired, o.edited, o.source)
    }).joinToString("\n")

fun State.shiftsCsv() = (listOf("id;number;car;start_msk;end_msk;planned_end_msk;bought;buy_cost;planned_fuel;goal;hist_norm;hist_norm_n;odo_start;odo_end;break_sec;imported;orders;gross;income;costs;net") +
    shifts.sortedBy { it.start }.map { s ->
        val st = stats(s, s.end ?: s.start)
        csv(s.id, s.number, s.car, dateIso(s.start), s.end?.let { dateIso(it) }, dateIso(s.plannedEnd), s.bought, money(s.buyCost), money(s.plannedFuel), money(s.goal),
            s.histNorm?.let { money(it) }, s.histNormN, s.odoStart, s.odoEnd, st.breakSec, s.imported, st.orders, money(st.gross), money(st.income), money(st.costs), money(st.net))
    }).joinToString("\n")

fun State.expensesCsv() = (listOf("id;shift_id;at_msk;kind;amount;income") +
    entries.sortedBy { it.at }.map { csv(it.id, it.shiftId, dateIso(it.at), it.kind, money(it.amount), it.income) }).joinToString("\n")

fun State.vehiclesCsv() = (listOf("car;shifts;orders;net") + (settings.cars + shifts.map { it.car }).distinct().map { car ->
    val ss = shifts.filter { it.car == car && it.end != null }
    csv(car, ss.size, ss.sumOf { ordersOf(it).size }, money(ss.sumOf { stats(it, it.end!!).net }))
}).joinToString("\n")

// ---------- Импорт отчёта парка ----------

data class ImportResult(val state: State, val updated: Int, val added: Int, val newShifts: Int, val compensations: Int, val skipped: Int)

/**
 * Отчёт парка «report_orders.csv» (27 колонок через «;»). По номеру заказа уточняет уже записанные заказы
 * (реальное время, пробег, чаевые, способ оплаты) и добавляет отсутствующие. Оплаченные отмены идут отдельным доходом.
 * У смен, собранных из отчёта, начало — подача первого заказа; новая смена — после перерыва больше 4 часов.
 */
fun State.importReport(text: String, newId: () -> Long): ImportResult {
    val fmt = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.ROOT).apply { timeZone = MSK }
    fun n(s: String) = (s.replace(',', '.').toDoubleOrNull() ?: 0.0).let { Math.round(it * 100) }
    var updated = 0; var added = 0; var comps = 0; var skipped = 0
    var s = this
    class Row(val from: Long, val o: Order)
    val fresh = mutableListOf<Row>()
    val newEntries = mutableListOf<Pair<Long, Entry>>()

    for (line in text.removePrefix("﻿").lineSequence().drop(1).filter { it.isNotBlank() }) {
        // ponytail: без поддержки кавычек — строка с «;» внутри адреса даст не 27 колонок и будет пропущена (и посчитана).
        val c = line.split(';')
        val money = c.size == 27 && (c[22].isNotBlank() || c[26].isNotBlank())
        if (c.getOrNull(1) != "Выполнен" && !money) continue
        // До 11.10.2026 в отчёте нет удержаний — чистый доход по таким заказам неизвестен.
        if (!money) { skipped++; continue }
        val from = runCatching { fmt.parse(c[7])!!.time }.getOrNull()
        val to = runCatching { fmt.parse(c[8])!!.time }.getOrNull()
        if (from == null || to == null) { skipped++; continue }
        val fare = n(c[13]); val service = -(n(c[22]) + n(c[23])); val park = -n(c[26]); val other = -n(c[24])
        val payout = fare - service - park - other
        if (c[1] != "Выполнен") {   // оплаченная отмена: доход, но не поездка
            if (entries.none { it.kind == "Компенсация за отмену" && it.at == to }) newEntries += to to Entry(newId(), 0, "Компенсация за отмену", payout, true, to)
            continue
        }
        val payment = when { c[14].isNotBlank() -> "Наличные"; c[17].isNotBlank() -> "Корпоративный"; else -> "Безналичные" }
        val fromReport = Order(
            id = 0, shiftId = 0, fare = fare, service = service, park = park, other = other, payout = payout, tips = n(c[18]) + n(c[20]),
            number = c[2], tariff = c[11].ifBlank { null }, payment = payment, durationSec = ((to - from) / 1000).toInt(), meters = (n(c[12]) / 100).toInt(),
            endAt = to, timeSource = TimeSource.REPORT, source = "report",
        )
        val known = s.orders.firstOrNull { it.number == c[2] }
        if (known != null) {
            // Деньги с экрана не трогаем, если заказ правили руками; время и недостающее берём из отчёта.
            val merged = known.copy(
                endAt = to, timeSource = TimeSource.REPORT, durationSec = fromReport.durationSec, meters = fromReport.meters,
                tariff = fromReport.tariff ?: known.tariff, payment = payment, tips = fromReport.tips,
                fare = if (known.edited) known.fare else fare, service = if (known.edited) known.service else service,
                park = if (known.edited) known.park else park, other = if (known.edited) known.other else other,
                payout = if (known.edited) known.payout else payout, checked = true,
            )
            if (merged != known) { updated++; s = s.copy(orders = s.orders.map { if (it.id == known.id) merged else it }) }
        } else fresh += Row(from, fromReport)
    }

    // Новые заказы: в существующую смену, если попадают в её время; иначе собираем смены из отчёта.
    var newShifts = 0
    val groups = mutableListOf<MutableList<Row>>()
    for (r in fresh.sortedBy { it.o.endAt }) {
        val home = s.shifts.firstOrNull { r.o.endAt!! >= it.start && r.o.endAt <= (it.end ?: Long.MAX_VALUE) }
        if (home != null) { s = s.copy(orders = s.orders + r.o.copy(id = newId(), shiftId = home.id)); added++; continue }
        if (groups.isEmpty() || r.from - groups.last().last().o.endAt!! > 4 * HOUR) groups += mutableListOf(r) else groups.last() += r
    }
    for (g in groups) {
        val start = g.first().from
        val bought = g.sumOf { it.o.park } * 100.0 / g.sumOf { it.o.fare }.coerceAtLeast(1) >= (settings.parkBoughtPct + settings.parkNormalPct) / 2
        val shift = Shift(
            id = newId(), number = null, car = settings.cars.first(), start = start, end = g.last().o.endAt, plannedEnd = start + settings.shiftHours * HOUR,
            bought = bought, buyCost = settings.buyCost, plannedFuel = settings.fuel,
            goal = if (isWeekend(start)) settings.goalWeekend else settings.goalWeekday, imported = true,
        )
        s = s.copy(shifts = (s.shifts + shift).sortedBy { it.start }, orders = s.orders + g.map { it.o.copy(id = newId(), shiftId = shift.id) })
        newShifts++; added += g.size
    }
    for ((at, e) in newEntries) {
        val home = s.shifts.firstOrNull { at >= it.start && at <= (it.end ?: Long.MAX_VALUE) } ?: continue
        s = s.copy(entries = s.entries + e.copy(shiftId = home.id)); comps++
    }
    return ImportResult(s, updated, added, newShifts, comps, skipped)
}

/** Старый формат (версия 0.1, shifts.json): рубли в Double, время заказа = время скриншота. */
data class LegacyOrder(val time: Long, val fare: Double, val service: Double, val park: Double, val other: Double, val total: Double, val checked: Boolean, val number: String?, val tariff: String?, val km: Double?, val dur: Int?)
data class LegacyShift(val start: Long, val end: Long?, val bought: Boolean, val orders: List<LegacyOrder>)

fun State.migrateLegacy(old: List<LegacyShift>, newId: () -> Long): State {
    var s = this
    for (ls in old.sortedBy { it.start }) {
        val shift = Shift(
            id = newId(), number = if (ls.start >= settings.experimentStart) s.nextShiftNumber() else null, car = settings.cars.first(),
            start = ls.start, end = ls.end, plannedEnd = ls.start + settings.shiftHours * HOUR, bought = ls.bought, buyCost = settings.buyCost,
            plannedFuel = settings.fuel, goal = if (isWeekend(ls.start)) settings.goalWeekend else settings.goalWeekday,
        )
        s = s.copy(shifts = s.shifts + shift)
        for (lo in ls.orders.sortedBy { it.time }) {
            fun k(x: Double) = Math.round(x * 100)
            val o = Order(
                id = newId(), shiftId = shift.id, fare = k(lo.fare), service = k(lo.service), park = k(lo.park), other = k(lo.other), payout = k(lo.total),
                number = lo.number?.takeIf { it.all(Char::isDigit) }, tariff = lo.tariff, durationSec = lo.dur, meters = lo.km?.let { (it * 1000).toInt() },
                shotAt = lo.time, checked = lo.checked,
            )
            s = s.copy(orders = s.orders + o).retimed(o.id)   // те же правила: загруженное пачкой теряет время
        }
    }
    return s
}
