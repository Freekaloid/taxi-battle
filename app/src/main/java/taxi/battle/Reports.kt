package taxi.battle

import java.text.SimpleDateFormat
import java.util.Locale

// Тексты для Telegram (HTML-разметка), экспорт и импорт отчёта парка. Всё — чистые функции.

private fun Shift.title() = "СМЕНА " + (number?.let { "№$it" } ?: date(start))

private fun pctText(part: Long, whole: Long) = pctOf(part, whole)?.let { " (${pct(it)})" } ?: ""

/** Детали из раскрытой карточки Яндекс Про, если автопилот их снял. */
fun orderExtra(o: Order): String? = listOfNotNull(
    o.surge?.takeIf { it > 0 }?.let { "📈 Повышенный спрос: ${rubK(it)}${pctText(it, o.fare)}" },
    o.commissionPct?.let { p -> "🎖 Комиссия Яндекса ${pct(p)}" + (o.commissionBasePct?.let { b -> " вместо ${pct(b)}" + (o.loyaltySaving?.let { " — уровень сэкономил ${rubK(it)}" } ?: "") } ?: "") },
    o.cardPrice?.let { "Цена: ${rubK(it)}" },
    o.additionalServices?.let { "Дополнительные услуги: ${rubK(it)}" },
    o.confirmedModeFee?.let { "Режим дохода: ${rubK(it)}${pctText(it, o.fare)}" },
    o.vat?.let { "НДС внутри комиссии: ${rubK(it)}" },
    o.loyaltyPts?.let { "Баллы лояльности: +$it" },
    listOfNotNull(o.pickupSec?.let { "подача ${minSec(it)}" }, o.waitSec?.let { "ожидание пассажира ${minSec(it)}" }, o.lateSec?.let { late(it) })
        .takeIf { it.isNotEmpty() }?.let { "🚗 " + it.joinToString(" · ") },
).takeIf { it.isNotEmpty() }?.joinToString("\n")

/** «10 мин 3 с», «15 с». */
fun minSec(sec: Long): String = if (sec >= 60) "${sec / 60} мин" + (if (sec % 60 != 0L && sec < 600) " ${sec % 60} с" else "") else "$sec с"

/** Опоздание к подаче относительно ожидаемого: «опоздал на 46 с» / «раньше на 2 мин». */
fun late(sec: Long): String = if (sec > 0) "опоздал к подаче на ${minSec(sec)}" else "к подаче раньше на ${minSec(-sec)}"

// ---------- Текстовая графика для Telegram ----------

/** Шкала из 10 делений: ▰▰▰▰▰▰▰▱▱▱. Больше 100% — полная шкала. */
fun bar(frac: Double, width: Int = 10): String {
    val n = Math.round(frac.coerceIn(0.0, 1.0) * width).toInt()
    return "▰".repeat(n) + "▱".repeat(width - n)
}

/** Мини-график: ▁▂▃▄▅▆▇█ по максимуму; ноль — «·», нет данных — пробел. */
fun spark(values: List<Long?>): String {
    val top = values.filterNotNull().maxOrNull()?.takeIf { it > 0 } ?: return values.joinToString("") { if (it == null) " " else "·" }
    return values.joinToString("") { v -> when { v == null -> " "; v <= 0 -> "·"; else -> "▁▂▃▄▅▆▇█"[((v * 8 - 1) / top).toInt().coerceIn(0, 7)].toString() } }
}

/** Отклонение от обычного: «+15% ▲», «−8% ▼», «≈». [higherIsBetter] — для ожидания меньше лучше. */
private fun delta(d: Double, higherIsBetter: Boolean = true): String = when {
    kotlin.math.abs(d) < 5 -> "≈ обычно"
    else -> (if (d > 0) "+" else "−") + pct1(kotlin.math.abs(d)) + " " + (if ((d > 0) == higherIsBetter) "▲" else "▼")
}

/** Доход по часам с начала смены: по часу на символ, только заказы с известным временем. */
fun State.hourly(shift: Shift, now: Long): List<Long> {
    val end = shift.end ?: now
    val n = ((end - shift.start + HOUR - 1) / HOUR).toInt().coerceIn(0, 24)
    val sums = LongArray(n)
    for (o in ordersOf(shift)) { val e = o.endAt ?: continue; val i = ((e - shift.start) / HOUR).toInt(); if (i in 0 until n) sums[i] += o.income }
    return sums.toList()
}

private fun State.hourlyLine(shift: Shift, now: Long): String? {
    val h = hourly(shift, now)
    if (h.size < 2 || h.all { it == 0L }) return null
    val best = h.indices.maxBy { h[it] }
    val from = shift.start + best * HOUR
    return "🕐 По часам: <code>${spark(h)}</code> · лучший ${clock(from)}–${clock(from + HOUR)}: ${rub(h[best])}" +
        if (ordersOf(shift).any { it.endAt == null }) " (без заказов задним числом)" else ""
}

/** Заказ против обычного по всей истории; null — для сравнения меньше 10 заказов. */
private fun State.vsUsual(o: Order): String? {
    val ref = orders.filter { it.id != o.id && it.checked }
    if (ref.size < 10) return null
    val g = gaps()
    val lines = mutableListOf<String>()
    val avgPay = ref.sumOf { it.income } / ref.size
    if (avgPay > 0) lines += "${"Получено".padEnd(12)}${rub(o.income)} · ${delta((o.income - avgPay) * 100.0 / avgPay)}"
    val rm = ref.filter { it.meters != null && it.meters > 0 }
    val mKm = o.meters?.takeIf { it > 0 }
    if (mKm != null && rm.size >= 10) {
        val mine = divR(o.income * 1000, mKm.toLong()); val usual = divR(rm.sumOf { it.income } * 1000, rm.sumOf { it.meters!!.toLong() })
        if (usual > 0) lines += "${"За км".padEnd(12)}${rubK(mine)} · ${delta((mine - usual) * 100.0 / usual)}"
    }
    val rd = ref.filter { it.durationSec != null && it.durationSec > 0 }
    val dur = o.durationSec?.takeIf { it > 0 }
    if (dur != null && rd.size >= 10) {
        val mine = divR(o.income * 3600, dur.toLong()); val usual = divR(rd.sumOf { it.income } * 3600, rd.sumOf { it.durationSec!!.toLong() })
        if (usual > 0) lines += "${"Час поездки".padEnd(12)}${rub(mine)} · ${delta((mine - usual) * 100.0 / usual)}"
    }
    val gap = g.before[o.id]
    val gs = ref.mapNotNull { g.before[it.id] }.sorted()
    if (gap != null && gs.size >= 10) {
        val med = gs[gs.size / 2]
        lines += "${"Ожидание".padEnd(12)}${hm(gap)} · " + when {
            med <= 0 -> "обычно ${hm(med)}"
            gap >= med * 2 -> "в ${String.format(java.util.Locale.ROOT, "%.1f", gap.toDouble() / med).replace('.', ',')} раза дольше обычного ⚠"
            else -> delta((gap - med) * 100.0 / med, higherIsBetter = false)
        }
    }
    return lines.takeIf { it.isNotEmpty() }?.joinToString("\n", "📐 <b>Против обычного</b> (по ${ref.size} заказам)\n<code>", "</code>")
}

/** Блок «цель, норма, прогноз» — общий для отчёта по заказу и /status. */
private fun State.goalBlock(shift: Shift, now: Long): String {
    val st = stats(shift, now)
    val fc = forecast(shift, now)
    val cmp = compare(shift, now)
    return buildString {
        appendLine("🎯 <b>Цель и прогноз</b>")
        appendLine("<code>Цель    ${bar(st.net.toDouble() / shift.goal)}</code> ${pct1(st.net * 100.0 / shift.goal)}")
        appendLine("Цель ${rub(shift.goal)}: ${rub(st.net)} · осталось ${rub(maxOf(0L, shift.goal - st.net))}" +
            (st.avgPayout?.takeIf { it > 0 && st.net < shift.goal && shift.end == null }?.let { " ≈ ${(shift.goal - st.net + it - 1) / it} заказов" } ?: ""))
        shift.historicalBaseline?.let { appendLine("Историческая норма ${rub(it)} (${shift.histNormN} смен): ${pctOf(st.net,it)?.let(::pct1) ?: "—"}") }
        if (fc != null && shift.end == null) {
            appendLine("<code>Прогноз ${bar(fc.goalPct / 100)}</code> ${pct1(fc.goalPct)}")
            append("Прогноз к ${clock(shift.plannedEnd)}: <b>${rub(fc.netAtEnd)}</b> чистыми")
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
        st.loadPct?.let { appendLine("Загрузка: ${pct1(it)} · вне поездок ${hm(st.outsideSec)}") }
        hourlyLine(shift, now)?.let { appendLine(it) }
        // Темп последнего часа против среднего часа смены.
        val lastHour = ordersOf(shift).filter { it.endAt != null && it.endAt > now - HOUR && it.endAt <= now }.sumOf { it.income }
        if (shift.end == null && st.elapsedSec >= 2 * 3600 && st.perHour != null && st.perHour > 0)
            appendLine("Последний час: ${rub(lastHour)} · средний час смены ${rub(st.perHour)} · ${delta((lastHour - st.perHour) * 100.0 / st.perHour)}")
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
        if (o.tips != null && o.tips > 0) appendLine("Чаевые: +${rubK(o.tips)} · всего с чаевыми <b>${rubK(o.income)}</b>")
        orderExtra(o)?.let { appendLine(it) }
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
        vsUsual(o)?.let { appendLine(); appendLine(it) }
        val best = os.maxByOrNull { it.income }
        if (os.size >= 3 && best != null) appendLine(
            if (best.id == o.id) "🏆 Лучший заказ смены по выплате"
            else "🏆 Лучший заказ смены: №${os.indexOf(best) + 1}" + (best.endAt?.let { " в ${clock(it)}" } ?: "") + " · ${rub(best.income)}" + (best.tariff?.let { " · $it" } ?: ""),
        )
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
        appendLine("Результат после учтённых расходов: <b>${rub(st.net)}</b>" + (if (st.preliminary) " (предварительно)" else "") + (st.netPerHour?.let { " · ${rub(it)}/ч" } ?: ""))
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

fun State.ordersCsv() = (listOf("id;shift_id;shift_number;car;number;end_at_msk;time_source;tariff;payment;fare;service;park;other;payout;tips;duration_sec;meters;checked;repaired;edited;source;surge;commission_pct;commission_base_pct;mode_fee;vat;loyalty_pts") +
    orders.sortedBy { it.sortKey }.map { o ->
        val s = shifts.firstOrNull { it.id == o.shiftId }
        csv(o.id, o.shiftId, s?.number, s?.car, o.number, o.endAt?.let { dateIso(it) }, o.timeSource, o.tariff, o.payment, money(o.fare), money(o.service), money(o.park), money(o.other),
            money(o.payout), o.tips?.let(::money), o.durationSec, o.meters, o.checked, o.repaired, o.edited, o.source,
            o.surge?.let { money(it) }, o.commissionPct, o.commissionBasePct, o.confirmedModeFee?.let { money(it) }, o.vat?.let { money(it) }, o.loyaltyPts)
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

// ---------- Недельный отчёт ----------

fun State.weekReport(start: Long): String {
    val w = week(start); val prev = week(start - 7 * DAY)
    val days = listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс")
    fun cmp(now: Long, was: Long) = if (was > 0) " (${if (now >= was) "+" else "−"}${pct1(kotlin.math.abs(now - was) * 100.0 / was)} к прошлой)" else ""
    return buildString {
        appendLine("📅 <b>НЕДЕЛЯ ${date(start).substringBefore(',')} – ${date(start + 6 * DAY).substringBefore(',')}</b>")
        if (w.shifts.isEmpty()) { append("Смен на этой неделе не было."); return@buildString }
        appendLine("Смен: ${w.shifts.size} · на линии ${String.format(java.util.Locale.ROOT, "%.1f", w.hours).replace('.', ',')} ч · заказов: ${w.orders}")
        appendLine("После удержаний: ${rub(w.income)}" + cmp(w.income, prev.income))
        appendLine("Чистыми: <b>${rub(w.net)}</b>" + cmp(w.net, prev.net))
        w.perHour?.let { appendLine("В час: ${rub(it)}" + (prev.perHour?.let { p -> cmp(it, p) } ?: "")) }
        appendLine("Цель закрыта в ${w.goalsHit} из ${w.shifts.size} смен")
        appendLine()
        appendLine("<code>" + days.indices.joinToString("\n") { d ->
            val v = w.byDay[d]
            days[d] + "  " + (v?.let { bar(it.toDouble() / (w.byDay.filterNotNull().maxOrNull()?.takeIf { m -> m > 0 } ?: 1L)) + "  " + rub(it) } ?: "—")
        } + "</code>")
        val worked = w.byDay.withIndex().filter { it.value != null }
        if (worked.size >= 2) {
            val best = worked.maxBy { it.value!! }; val worst = worked.minBy { it.value!! }
            appendLine("Лучший день: ${days[best.index]} · ${rub(best.value!!)} · слабый: ${days[worst.index]} · ${rub(worst.value!!)}")
        }
        val os = w.shifts.flatMap { ordersOf(it) }
        tariffStats(os).filter { it.orders >= 3 && it.perRideHour != null }.maxByOrNull { it.perRideHour!! }
            ?.let { appendLine("Самый доходный тариф недели: ${it.name} · ${rub(it.perRideHour!!)}/ч поездки (${it.orders} зак.)") }
    }.trimEnd()
}

// ---------- Экспорт для ИИ ----------

/**
 * Один файл для анализа в ChatGPT или Claude: описание полей и оговорок, сводка и три таблицы в рублях.
 * Токены и служебные id не выгружаются.
 */
fun State.aiExport(now: Long): String {
    val g = gaps()
    val done = shifts.filter { it.end != null }.sortedBy { it.start }
    val full = done.filter { it.end!! - it.start >= COMPARABLE_MS }.map { stats(it, it.end!!) }
    fun num(sh: Shift) = sh.number?.toString() ?: ("и" + dateIso(sh.start).substring(0, 10))
    fun r1(x: Double?) = x?.let { String.format(Locale.ROOT, "%.1f", it) }
    return buildString {
        appendLine("# Рабство Яндекса — выгрузка для анализа")
        appendLine()
        appendLine("Сформировано ${dateIso(now)} МСК. Деньги — в рублях с копейками (точка — десятичный разделитель), время — московское, таблицы — CSV через «;».")
        appendLine()
        appendLine("## Как читать")
        appendLine("- «Выручка» — сколько заплатил пассажир. «Получено» — выплата водителю после удержаний Яндекса, парка и налога, плюс чаевые.")
        appendLine("- «Чистыми» — получено минус топливо, покупка смены и прочие расходы. Если топливо_факт = нет, топливо плановое и прибыль расчётная.")
        appendLine("- Режим: «покупка» — купленная смена (фиксированная плата, ниже комиссия Яндекса, выше комиссия парка), «комиссия» — обычный режим.")
        appendLine("- Смены с номером «и…» собраны из отчёта парка: их начало — подача первого заказа, ожидание первого заказа не учтено.")
        appendLine("- Время заказа «неизвестно» — заказ загружен по скриншоту задним числом; для анализа по часам такие заказы не годятся.")
        appendLine("- ожидание_до_мин — минуты без пассажира перед заказом (от конца прошлого или начала смены), без подтверждённых перерывов.")
        appendLine("- Смены короче 6 часов в нормы и сравнения приложения не входят, но в таблице есть.")
        appendLine("- Поля «повышенный_спрос … опоздание_к_подаче_мин» есть только у заказов, снятых автопилотом из раскрытой карточки Яндекс Про; пусто — данных нет, а не ноль.")
        appendLine("- У таких заказов «завершён» — точное «Выполнено» из карточки; подача — от «Создан» до «На месте», ожидание пассажира — от «На месте» до «В пути».")
        appendLine("- В конце — распознанный текст карточек (до 30 последних). Его читала латинская модель OCR: кириллица в нём искажена латинскими двойниками, числа надёжны.")
        appendLine()
        appendLine("## Настройки")
        val st = settings
        appendLine("Цель чистыми: будни ${money(st.goalWeekday)}, выходные ${money(st.goalWeekend)}. Покупка смены ${money(st.buyCost)}. Плановое топливо ${money(st.fuel)}. " +
            "Ночная смена — с ${st.nightStartHour}:00. Плановая длительность ${st.shiftHours} ч. Автомобили: ${st.cars.joinToString(", ")}.")
        appendLine()
        appendLine("## Сводка")
        appendLine("Завершённых смен: ${done.size}, из них от 6 часов: ${full.size}. Заказов: ${orders.size}.")
        if (full.isNotEmpty()) {
            appendLine("Средняя чистая прибыль за смену от 6 часов: ${money(full.sumOf { it.net } / full.size)}.")
            full.mapNotNull { it.perHour }.takeIf { it.isNotEmpty() }?.let { appendLine("Средний доход после удержаний в час: ${money(it.sum() / it.size)}.") }
        }
        active?.let { appendLine("Сейчас идёт смена ${num(it)} с ${clock(it.start)}.") }
        appendLine()
        appendLine("## Смены")
        appendLine("```csv")
        appendLine("смена;дата;начало;конец;машина;режим;часов;перерывы_мин;заказов;выручка;получено;топливо;топливо_факт;покупка_смены;прочие_расходы;чистыми;получено_в_час;чистыми_в_час;загрузка_проц;км_с_пассажиром;км_по_одометру;цель")
        for (sh in shifts.sortedBy { it.start }) {
            val x = stats(sh, sh.end ?: now)
            appendLine(csv(num(sh), dateIso(sh.start).substring(0, 10), clock(sh.start), sh.end?.let { clock(it) } ?: "идёт", sh.car, if (sh.bought) "покупка" else "комиссия",
                r1(x.elapsedSec / 3600.0), x.breakSec / 60, x.orders, money(x.gross), money(x.income), money(x.fuel), if (x.fuelActual) "да" else "нет",
                money(x.buyCost), money(x.otherCosts), money(x.net), x.perHour?.let { money(it) }, x.netPerHour?.let { money(it) }, r1(x.loadPct),
                x.meters / 1000, x.odoKm, money(sh.goal)))
        }
        appendLine("```")
        appendLine()
        appendLine("## Заказы")
        appendLine("```csv")
        appendLine("смена;номер_заказа;завершён;источник_времени;тариф;оплата;выручка;яндекс;парк;другие;получено;чаевые;мин_поездки;км;ожидание_до_мин;суммы_сходятся;повышенный_спрос;комиссия_яндекса_проц;комиссия_без_уровня_проц;режим_дохода;ндс_в_комиссии;баллы_лояльности;создан;на_месте;в_пути;подача_мин;ожидание_пассажира_мин;опоздание_к_подаче_мин")
        for (sh in shifts.sortedBy { it.start }) for (o in ordersOf(sh)) {
            appendLine(csv(num(sh), o.number, o.endAt?.let { dateIso(it) } ?: "неизвестно",
                when (o.timeSource) { TimeSource.REPORT -> "отчёт парка"; TimeSource.SCREENSHOT -> "скриншот"; TimeSource.MANUAL -> "вручную"; TimeSource.UNKNOWN -> "неизвестно" ; TimeSource.CARD -> "карточка Яндекс Про" },
                o.tariff, o.payment, money(o.fare), money(o.service), money(o.park), money(o.other), money(o.income), o.tips?.let(::money),
                o.durationSec?.let { r1(it / 60.0) }, o.meters?.let { r1(it / 1000.0) }, g.before[o.id]?.let { r1(it / 60.0) }, if (o.checked) "да" else "нет",
                o.surge?.let { money(it) }, o.commissionPct, o.commissionBasePct, o.confirmedModeFee?.let { money(it) }, o.vat?.let { money(it) }, o.loyaltyPts,
                o.createdAt?.let { dateIso(it) }, o.arrivedAt?.let { dateIso(it) }, o.pickedAt?.let { dateIso(it) },
                o.pickupSec?.let { r1(it / 60.0) }, o.waitSec?.let { r1(it / 60.0) }, o.lateSec?.let { r1(it / 60.0) }))
        }
        appendLine("```")
        val cards = orders.filter { it.card != null }.sortedBy { it.sortKey }.takeLast(30)
        if (cards.isNotEmpty()) {
            appendLine()
            appendLine("## Тексты карточек Яндекс Про")
            for (o in cards) { appendLine("### Заказ ${o.number ?: "?"}"); appendLine("```"); appendLine(o.card); appendLine("```") }
        }
        if (entries.isNotEmpty()) {
            appendLine()
            appendLine("## Расходы и доходы вне заказов")
            appendLine("```csv")
            appendLine("смена;время;вид;сумма;тип")
            val byId = shifts.associateBy { it.id }
            for (e in entries.sortedBy { it.at }) appendLine(csv(byId[e.shiftId]?.let { num(it) }, dateIso(e.at), e.kind, money(e.amount), if (e.income) "доход" else "расход"))
            appendLine("```")
        }
    }
}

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
