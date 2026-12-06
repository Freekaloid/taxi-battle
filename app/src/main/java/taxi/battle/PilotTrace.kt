package taxi.battle

internal enum class Phase { START, PREPARE, FIRST_FRAME, VERIFY_FRAME, COMPARE, DISPATCH, AFTER_GESTURE, CARD }
internal enum class Observation { CONFIRMED, UNCONFIRMED, DANGER }
internal enum class FrameSide { ORIGINAL, FRESH, AFTER }
internal enum class Target { PROFILE, HISTORY, COMPLETED, DETAIL, SCROLL, RETURN }
internal enum class Source { OWN, YANDEX, OTHER, UNKNOWN }
internal fun sourceOf(pkg: CharSequence?, own: String): Source = when (pkg?.toString()) {
    null, "" -> Source.UNKNOWN
    own -> Source.OWN
    "ru.yandex.taximeter" -> Source.YANDEX
    else -> Source.OTHER
}

internal enum class TraceCode {
    ROUTE_BACK, ROUTE_CLICK, ROUTE_SCROLL, CARD_FIELDS, NAV_ELEMENT, NAV_NODE, NAV_EVIDENCE_CHANGED, OVERLAY_MEASURED, PREPARE_START, OCR_WARMUP_START, OCR_CLIENT_READY, OCR_WARMUP_END, OVERLAY_STABLE, PREPARE_END, CONTEXT_RECHECK, PROTECTED_CAPTURE_START,
    START, END, ACCESSIBILITY, OVERLAY_BEFORE, LABEL_UPDATED, OVERLAY_LAYOUT, LOOK,
    REVISION_CHANGED, FRAME_STALE, FRAME_SIZE_CHANGED, LINE_ORDER_CHANGED, LINE_COUNT_CHANGED,
    TARGET_TEXT_CHANGED, TARGET_BOUNDS_CHANGED, OTHER_TEXT_CHANGED, OTHER_BOUNDS_CHANGED,
    TARGET_MISSING, TARGET_AMBIGUOUS, SCREEN_CHECK, GESTURE_ACCEPTED, GESTURE_COMPLETED,
    GESTURE_REJECTED, GESTURE_CANCELLED, GESTURE_CALLBACK_TIMEOUT, COST_CONFLICT, NUMBER_CONFLICT, TIMELINE_CONFLICT
}
internal data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    operator fun minus(old: Bounds) = Bounds(left-old.left, top-old.top, right-old.right, bottom-old.bottom)
}
internal fun OcrLine.bounds() = Bounds(left, top, right, bottom)

internal fun overlayMatch(eventWindow: Int, buttonWindow: Int?): Boolean? =
    if (eventWindow < 0 || buttonWindow == null || buttonWindow < 0) null else eventWindow == buttonWindow

internal data class LookMetrics(val start: Long, val end: Long, val captureMs: Long?, val copyMs: Long?,
    val ocrMs: Long?, val revStart: Long, val revEnd: Long, val sources: Set<Source> = emptySet()) {
    val duration get() = end - start
    val events get() = revEnd - revStart
    val stale get() = duration > 2000
    fun failures() = buildList {
        if (revStart != revEnd) add(TraceCode.REVISION_CHANGED)
        if (stale) add(TraceCode.FRAME_STALE)
    }
}
internal enum class Callback { NONE, COMPLETED, CANCELLED }
internal fun gestureOutcome(accepted: Boolean, callback: Callback) = when {
    !accepted -> TraceCode.GESTURE_REJECTED
    callback == Callback.NONE -> TraceCode.GESTURE_CALLBACK_TIMEOUT
    callback == Callback.CANCELLED -> TraceCode.GESTURE_CANCELLED
    else -> TraceCode.GESTURE_COMPLETED
}

// Fields are closed enums and numbers only. Never pass an OCR line or an Android event here.
internal data class TraceEvent(val code: TraceCode, val time: Long, val phase: Phase, val target: Target,
    val screen: PilotScreen?, val side: FrameSide? = null, val observed: Observation? = null, val stop: PilotStop? = null, val look: LookMetrics? = null,
    val source: Source? = null, val eventType: Int? = null, val eventUptime: Long? = null,
    val ownOverlay: Boolean? = null, val revision: Long? = null, val duringOcr: Boolean? = null, val bounds: Bounds? = null,
    val delta: Bounds? = null, val countBefore: Int? = null, val countAfter: Int? = null,
    val navLabel: NavLabel? = null, val evidence: Evidence? = null, val node: NavNode? = null,
    val buttonState: ButtonState? = null, val durationMs: Long? = null, val fieldMask: Long? = null, val sent: Boolean? = null, val callback: Callback? = null) {
    fun render() = buildString {
        append("$time мс · $phase/$target · $code")
        screen?.let { append(" · ожидается=$it") }
        side?.let { append(" · кадр=$it") }
        observed?.let { append(" · проверка=$it") }
        stop?.let { append(" · итог=$it") }
        look?.let { append(" · начало=${it.start} конец=${it.end} всего=${it.duration} снимок=${it.captureMs ?: "—"} копия=${it.copyMs ?: "—"} OCR=${it.ocrMs ?: "—"} мс rev=${it.revStart}→${it.revEnd} событий=${it.events} источники=${it.sources} >2000=${it.stale}") }
        source?.let { append(" · $it overlay=$ownOverlay тип=$eventType uptime=$eventUptime rev=${revision?.minus(1)}→$revision OCR=$duringOcr") }
        buttonState?.let { append(" · кнопка=$it") }
        fieldMask?.let { append(" · поля=$it") }
        durationMs?.let { append(" · длительность=$it мс") }
        navLabel?.let { append(" · элемент=$it источник=$evidence") }
        node?.let { append(" · узел=${it.bounds} виден=${it.visible} включён=${it.enabled} нажатие=${it.clickable} текст=${it.fromText} описание=${it.fromDescription} id=${it.hasId}") }
        bounds?.let { append(" · границы=$it размер=${it.right-it.left}×${it.bottom-it.top}") }
        delta?.let { append(" · Δpx=$it") }
        countBefore?.let { append(" · строк=$it→$countAfter") }
        sent?.let { append(" · принят=$it callback=$callback") }
    }
}

internal class PilotTrace {
    private val events = ArrayDeque<TraceEvent>()
    private var dropped = 0
    fun add(event: TraceEvent) {
        if (events.size == 512) { events.removeFirst(); dropped++ }
        events.addLast(event)
    }
    fun render() = "Время от загрузки планшета, мс. Пропущено ранних событий: $dropped\n" +
        events.joinToString("\n") { it.render() }
}

internal data class Difference(val code: TraceCode, val bounds: Bounds? = null, val delta: Bounds? = null,
    val side: FrameSide? = null, val observed: Observation? = null)
internal fun frameDifferences(old: PilotFrame, fresh: PilotFrame, a: OcrLine, b: OcrLine) = buildList {
    if (old.elements != fresh.elements || (old.original != fresh.original && old.lines == fresh.lines)) add(Difference(TraceCode.NAV_EVIDENCE_CHANGED))
    if (old.w != fresh.w || old.h != fresh.h) {
        val size = Bounds(0,0,fresh.w,fresh.h)
        add(Difference(TraceCode.FRAME_SIZE_CHANGED, size, size - Bounds(0,0,old.w,old.h)))
    }
    if (old.lines.size != fresh.lines.size) add(Difference(TraceCode.LINE_COUNT_CHANGED))
    if (a.text != b.text) add(Difference(TraceCode.TARGET_TEXT_CHANGED))
    if (a.bounds() != b.bounds()) add(Difference(TraceCode.TARGET_BOUNDS_CHANGED, b.bounds(), b.bounds()-a.bounds()))
    val before = old.lines.map { it.text }
    val after = fresh.lines.map { it.text }
    val permuted = before != after && before.groupingBy { it }.eachCount() == after.groupingBy { it }.eachCount()
    val sameRows = old.lines.groupingBy { it }.eachCount() == fresh.lines.groupingBy { it }.eachCount()
    if (permuted || (sameRows && old.lines != fresh.lines)) add(Difference(TraceCode.LINE_ORDER_CHANGED))
    val others = old.lines.filterNot { it === a }
    val newOthers = fresh.lines.filterNot { it === b }
    if (others.groupingBy { it.text }.eachCount() != newOthers.groupingBy { it.text }.eachCount())
        add(Difference(TraceCode.OTHER_TEXT_CHANGED))
    // Compare occurrences of the same text; inserting or reordering a row alone is not displacement.
    val byText = others.groupBy { it.text }.mapValues { ArrayDeque(it.value) }
    if (!sameRows) for (line in newOthers) {
        val prev = byText[line.text]?.removeFirstOrNull() ?: continue
        if (prev.bounds() != line.bounds()) {
            add(Difference(TraceCode.OTHER_BOUNDS_CHANGED, delta = line.bounds()-prev.bounds()))
            break
        }
    }
}
