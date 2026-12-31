package app.funke

/** Zuschnittrahmen in Bildpixeln. Reine Rechnung ohne Android, damit sie sich testen lässt. */
data class Frame(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
}

enum class Handle { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, MOVE }

/** Größter mittiger Rahmen; [aspect] ist Breite durch Höhe, null für das ganze Bild. */
fun fullFrame(width: Float, height: Float, aspect: Float?): Frame {
    if (aspect == null) return Frame(0f, 0f, width, height)
    val w = minOf(width, height * aspect)
    val h = w / aspect
    return Frame((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
}

/** Ecke in Reichweite, sonst Verschieben. */
fun handleAt(f: Frame, x: Float, y: Float, reach: Float): Handle {
    val left = kotlin.math.abs(x - f.left) <= reach
    val right = kotlin.math.abs(x - f.right) <= reach
    val top = kotlin.math.abs(y - f.top) <= reach
    val bottom = kotlin.math.abs(y - f.bottom) <= reach
    return when {
        right && bottom -> Handle.BOTTOM_RIGHT
        left && top -> Handle.TOP_LEFT
        right && top -> Handle.TOP_RIGHT
        left && bottom -> Handle.BOTTOM_LEFT
        else -> Handle.MOVE
    }
}

/** Zieht eine Ecke oder den ganzen Rahmen, ohne das Bild zu verlassen. */
fun dragFrame(f: Frame, handle: Handle, dx: Float, dy: Float, width: Float, height: Float, aspect: Float?): Frame {
    if (handle == Handle.MOVE) {
        val x = dx.coerceIn(-f.left, maxOf(-f.left, width - f.right))
        val y = dy.coerceIn(-f.top, maxOf(-f.top, height - f.bottom))
        return Frame(f.left + x, f.top + y, f.right + x, f.bottom + y)
    }
    val left = handle == Handle.TOP_LEFT || handle == Handle.BOTTOM_LEFT
    val top = handle == Handle.TOP_LEFT || handle == Handle.TOP_RIGHT
    // Die gegenüberliegende Ecke bleibt stehen.
    val anchorX = if (left) f.right else f.left
    val anchorY = if (top) f.bottom else f.top
    val roomX = if (left) anchorX else width - anchorX
    val roomY = if (top) anchorY else height - anchorY
    val smallest = minOf(48f, width, height)
    var w = (f.width + if (left) -dx else dx).coerceIn(minOf(smallest, roomX), roomX)
    var h = (f.height + if (top) -dy else dy).coerceIn(minOf(smallest, roomY), roomY)
    if (aspect != null) {
        w = minOf(maxOf(w, h * aspect), roomX, roomY * aspect)
        h = w / aspect
    }
    val x = if (left) anchorX - w else anchorX
    val y = if (top) anchorY - h else anchorY
    return Frame(x, y, x + w, y + h)
}
