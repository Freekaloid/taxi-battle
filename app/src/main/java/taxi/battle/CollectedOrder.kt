package taxi.battle

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private val zone = ZoneOffset.ofHours(3)
private fun dayAt(ms: Long) = Instant.ofEpochMilli(ms).atOffset(zone).toLocalDate()

// Only the selected, explicitly completed row provides calendar context.
internal fun historyDay(parts: List<String>, now: Long): LocalDate? {
    val dates = parts.mapNotNull { line ->
        val caption = line.substringBefore(" · ").trim()
        when (caption.lowercase()) {
            "сегодня" -> dayAt(now)
            "вчера" -> dayAt(now).minusDays(1)
            else -> readCardHeader("$caption · 00:00")?.date ?: readCardHeader(line)?.date
        }
    }
    return dates.distinct().singleOrNull()
}

// Offer a date only when a fully validated order belongs to the active shift.
// The owner confirms the year that is absent from the card.
internal fun PilotAssessment.suggestDate(state: State, now: Long): LocalDate? {
    val sh = state.active ?: return null
    if (historyDate != null || card.header?.date != null) return null
    val first = dayAt(sh.start)
    val last = dayAt(minOf(now, sh.plannedEnd))
    return (first.year..last.year).mapNotNull { year ->
        readCardHeader("${card.header?.dateText} $year · 00:00")?.date
    }.filter { date ->
        date in first..last && resolve(state,now,date).order?.shiftId == sh.id
    }.singleOrNull()
}

internal data class SaveDecision(val code: PilotStop, val order: Order? = null)

internal fun PilotAssessment.resolve(state: State, now: Long, confirmed: LocalDate? = null): SaveDecision {
    fun stop(code: PilotStop) = SaveDecision(code)
    val r = review ?: return stop(PilotStop.PARTIAL)
    val h = card.header ?: return stop(PilotStop.DATE)
    val times = card.stages ?: return stop(PilotStop.PARTIAL)
    val cost = card.cost ?: return stop(PilotStop.PARTIAL)
    val number = card.number ?: return stop(PilotStop.PARTIAL)
    if (!r.complete || !cost.checked || cost.repaired || card.conflict || card.details?.number != number ||
        !number.matches(Regex("""\d{6,12}"""))) return stop(PilotStop.PARTIAL)
    if (state.orders.any { it.number?.trim() == number }) return stop(PilotStop.DUPLICATE)
    if (state.loose.any { it.d.number.trim() == number }) return stop(PilotStop.REVIEW_DUP)

    fun matches(d: LocalDate) = if (h.date != null) h.date == d else
        readCardHeader("${h.dateText} ${d.year} · 00:00")?.date == d
    val known = listOfNotNull(h.date, historyDate).distinct()
    val fixed = confirmed ?: known.singleOrNull()
    if (fixed != null && (!matches(fixed) || h.date?.let { it != fixed } == true)) return stop(PilotStop.DATE)
    if (known.size > 1 || historyDate?.let { !matches(it) || (confirmed != null && confirmed != it) } == true) return stop(PilotStop.DATE)
    val years = state.shifts.flatMap { shift ->
        dayAt(shift.start).year..dayAt(shift.end ?: minOf(now,shift.plannedEnd)).year
    }.distinct()
    val dates = fixed?.let(::listOf) ?: years.mapNotNull { readCardHeader("${h.dateText} $it · 00:00")?.date }
    fun epochs(date: LocalDate): Map<String,Long>? {
        // At midnight the header can refer to either day. Locate its minute in the trip interval.
        val nextDay = times.done < times.created
        val headerOnFirst = h.startMinute >= times.created / 60
        val headerOnLast = h.startMinute <= times.done / 60
        if (nextDay && headerOnFirst == headerOnLast) return null
        val doneDay = if (nextDay && headerOnFirst) date.plusDays(1) else date
        val finish = doneDay.atStartOfDay().toInstant(zone).toEpochMilli() + times.done * 1000L
        return times.epochs(finish)
    }
    val timelines = dates.mapNotNull { d -> epochs(d)?.let { d to it } }
    if (dates.isNotEmpty() && timelines.isEmpty()) return stop(PilotStop.DATE)
    val matches = timelines.flatMap { (date,t) ->
        val start = t.getValue("created")
        val end = t.getValue("done")
        state.shifts.filter { start >= it.start && end <= now && end <= (it.end ?: minOf(it.plannedEnd,now)) }
            .map { Triple(date,t,it) }
    }
    if (matches.map { it.first }.distinct().size > 1) return stop(PilotStop.DATE)
    if (matches.size > 1) return stop(PilotStop.MANY_SHIFTS)
    val match = matches.singleOrNull() ?: return stop(PilotStop.NO_SHIFT)
    // An open shift alone cannot establish the year of an undated historical trip.
    val shift = match.third
    if (shift.id == 1796562285408L) return stop(PilotStop.NO_SHIFT) // Тестовая смена владельца.
    val live = state.active?.id == shift.id && now in shift.start..shift.plannedEnd
    if (fixed == null && shift.end == null) {
        val created = match.second.getValue("created")
        val established = live && state.orders.any { order ->
            val anchor = order.calendarConfirmedAt
            order.shiftId == shift.id && order.source == "card" && !order.edited && anchor != null && anchor in shift.start..created &&
                order.endAt?.let { it in shift.start..anchor } == true
        }
        if (!established) return stop(PilotStop.DATE)
    }
    if (state.orders.any { it.shiftId == shift.id && it.number.isNullOrBlank() && it.fare == cost.fare })
        return stop(PilotStop.REVIEW_DUP)
    val t = match.second
    val extra = card.extra
    val details = requireNotNull(card.details)
    return SaveDecision(PilotStop.SAVED, Order(0,shift.id,cost.fare,cost.service,cost.park,cost.other,cost.total,
        tips=card.tips, number=number, tariff=details.tariff, payment=details.payment, meters=details.meters,
        durationSec=details.durationSec, endAt=t["done"], timeSource=TimeSource.CARD, source="card",
        surge=extra.surge, commissionPct=extra.commissionPct, commissionBasePct=extra.commissionBasePct,
        vat=extra.vat, modeFee=extra.modeFee, createdAt=t["created"], departedAt=t["departed"],
        arrivedAt=t["arrived"], pickedAt=t["picked"], etaAt=t["eta"], recognized=r.fields,
        calendarConfirmedAt=now.takeIf { live && confirmed != null && match.first == dayAt(now) },
        tax=card.tax, serviceCommission=extra.commission, finalPayout=r.fields["Итого"]?.let(::signedKopecks),
        statedLoyaltySaving=r.fields["Экономия от лояльности"]?.let(::signedKopecks)))
}
