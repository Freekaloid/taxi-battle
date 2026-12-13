package taxi.battle

internal fun Bounds.contains(b: Bounds) = b.left >= left && b.right <= right && b.top >= top && b.bottom <= bottom &&
    b.right > b.left && b.bottom > b.top
internal fun sameCaption(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase=true)

