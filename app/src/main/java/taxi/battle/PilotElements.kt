package taxi.battle

internal enum class NavLabel(val caption: String) {
    PROFILE("Профиль"), HISTORY("История заказов"), OFFLINE("Выйти на линию"),
    OFFLINE_STATUS("Вы находитесь вне линии"), OFFLINE_SHORT("Вы не на линии"), COMPLETED("Завершён")
}
internal enum class Evidence { ABSENT, OCR, ACCESSIBILITY, BOTH, AMBIGUOUS, CONFLICT, COVERED }
internal data class NavNode(val label: NavLabel, val bounds: Bounds, val visible: Boolean, val enabled: Boolean,
    val clickable: Boolean, val window: Int, val fromText: Boolean, val fromDescription: Boolean, val hasId: Boolean)
internal data class Element(val label: NavLabel, val evidence: Evidence, val nodes: List<NavNode>,
    val rawHits: Int, val keptHits: Int, val row: OcrLine? = null) {
    val blocksGesture get() = evidence == Evidence.CONFLICT || evidence == Evidence.COVERED || evidence == Evidence.AMBIGUOUS
}
internal fun Bounds.contains(b: Bounds) = b.left >= left && b.right <= right && b.top >= top && b.bottom <= bottom &&
    b.right > b.left && b.bottom > b.top
internal fun Bounds.intersects(b: Bounds) = left < b.right && right > b.left && top < b.bottom && bottom > b.top
internal fun sameCaption(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase=true)

// Inputs are from the same protected capture. The node only selects a region; only a measured glyph box can become a target.
internal fun resolveElement(label: NavLabel, nodes: List<NavNode>, window: Int, raw: List<OcrLine>,
    visible: List<OcrLine>, covers: List<Bounds>, russian: (OcrLine) -> String): Element {
    val candidates = nodes.filter { it.label == label && it.window == window }
    val rawHits = raw.count { it.norm == norm(label.caption) }
    val hits = visible.filter { it.norm == norm(label.caption) }
    fun result(e: Evidence, row: OcrLine? = null) = Element(label,e,candidates,rawHits,hits.size,row)
    if (hits.size > 1 || candidates.size > 1) return result(Evidence.AMBIGUOUS)
    val hit = hits.singleOrNull()
    val node = candidates.singleOrNull() ?: return when {
        hit != null && covers.any { it.intersects(hit.bounds()) } -> result(Evidence.COVERED)
        hit != null -> result(Evidence.OCR,hit)
        rawHits > 0 -> result(Evidence.COVERED)
        else -> result(Evidence.ABSENT)
    }
    if (!node.visible || !node.enabled) return result(if (hit == null) Evidence.ABSENT else Evidence.CONFLICT)
    if (hit != null && !node.bounds.contains(hit.bounds())) return result(Evidence.CONFLICT)
    val rows = raw.filter { node.bounds.contains(it.bounds()) }
    if (rows.size > 1) return result(Evidence.AMBIGUOUS)
    val row = rows.singleOrNull() ?: return result(Evidence.ACCESSIBILITY)
    if (row !in visible || covers.any { it.intersects(row.bounds()) }) return result(Evidence.COVERED)
    val other = NavLabel.entries.any { it != label && norm(it.caption) == row.norm }
    if (other || PilotFrame.dangerous(row.text)) return result(Evidence.CONFLICT)
    val read = russian(row)
    if (read.isBlank()) return if (hit == row) result(Evidence.BOTH,row) else result(Evidence.ACCESSIBILITY)
    if (!sameCaption(read,label.caption)) return result(Evidence.CONFLICT)
    return result(Evidence.BOTH,row.copy(text=label.caption))
}
