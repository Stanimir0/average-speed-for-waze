package com.avgspeed.companion.domain

/** Safe screen area in physical pixels, excluding system bars and cutouts. */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** Widget position as a fraction (0..1) of the free space inside the safe area. */
data class NormalizedPosition(val x: Float, val y: Float)

object OverlayGeometry {
    fun clamp(x: Int, y: Int, width: Int, height: Int, bounds: Bounds): Pair<Int, Int> {
        val maxX = maxOf(bounds.left, bounds.right - width)
        val maxY = maxOf(bounds.top, bounds.bottom - height)
        return x.coerceIn(bounds.left, maxX) to y.coerceIn(bounds.top, maxY)
    }

    fun normalize(x: Int, y: Int, width: Int, height: Int, bounds: Bounds): NormalizedPosition {
        val freeX = bounds.right - bounds.left - width
        val freeY = bounds.bottom - bounds.top - height
        val nx = if (freeX <= 0) 0f else (x - bounds.left).toFloat() / freeX
        val ny = if (freeY <= 0) 0f else (y - bounds.top).toFloat() / freeY
        return NormalizedPosition(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
    }

    fun denormalize(p: NormalizedPosition, width: Int, height: Int, bounds: Bounds): Pair<Int, Int> {
        val freeX = maxOf(0, bounds.right - bounds.left - width)
        val freeY = maxOf(0, bounds.bottom - bounds.top - height)
        return clamp(
            bounds.left + Math.round(p.x * freeX),
            bounds.top + Math.round(p.y * freeY),
            width, height, bounds,
        )
    }

    /** Bottom-right, raised above Waze's bottom bar. */
    fun defaultPosition(width: Int, height: Int, bounds: Bounds, sideMargin: Int, bottomMargin: Int) =
        clamp(bounds.right - width - sideMargin, bounds.bottom - height - bottomMargin, width, height, bounds)
}
