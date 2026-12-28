package io.github.wuttttta.fastlearn

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A rectangle in whole pixels; right and bottom are exclusive. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

/**
 * Relates the overlay view to the captured image. The frozen picture is drawn and the marked area is
 * cut out with this same mapping, so what is sent is what was inside the box.
 */
class ScreenMap(
    private val imageW: Int,
    private val imageH: Int,
    private val screenW: Int,
    private val screenH: Int,
    private val viewLeft: Int,
    private val viewTop: Int,
) {
    /** Where the whole image goes, in view coordinates: left, top, right, bottom. */
    fun imageInView() = floatArrayOf(
        -viewLeft.toFloat(), -viewTop.toFloat(),
        (screenW - viewLeft).toFloat(), (screenH - viewTop).toFloat(),
    )

    /** A drag between two view points, in any direction, as image pixels. */
    fun toImage(x1: Float, y1: Float, x2: Float, y2: Float): Box {
        val sx = imageW.toFloat() / screenW
        val sy = imageH.toFloat() / screenH
        val left = floor((min(x1, x2) + viewLeft) * sx).toInt().coerceIn(0, imageW - 1)
        val top = floor((min(y1, y2) + viewTop) * sy).toInt().coerceIn(0, imageH - 1)
        val right = ceil((max(x1, x2) + viewLeft) * sx).toInt().coerceIn(left + 1, imageW)
        val bottom = ceil((max(y1, y2) + viewTop) * sy).toInt().coerceIn(top + 1, imageH)
        return Box(left, top, right, bottom)
    }
}

/** True when the answer should go at the top, away from a mark in the lower half. */
fun panelGoesOnTop(mark: Box?, imageH: Int): Boolean =
    mark != null && mark.top + mark.bottom > imageH

object ImageSize {
    // Limits of the current Claude models: larger pictures are shrunk on arrival, so sending more
    // only costs upload time. https://platform.claude.com/docs/en/build-with-claude/vision
    private const val MAX_EDGE = 2576
    private const val MAX_TOKENS = 4784
    private const val PATCH = 28

    /** Below this, a picture is hard to read for the model, so it is enlarged. */
    private const val SMALL_EDGE = 200
    private const val OVERVIEW_EDGE = 1000

    fun tokens(w: Int, h: Int) = ((w + PATCH - 1) / PATCH) * ((h + PATCH - 1) / PATCH)

    /** Size for the marked area: full resolution unless that is over the model's limit. */
    fun detail(w: Int, h: Int): Pair<Int, Int> {
        val longEdge = max(w, h)
        val shortEdge = min(w, h)
        if (shortEdge < SMALL_EDGE) {
            val up = min(min(3f, SMALL_EDGE.toFloat() / shortEdge), MAX_EDGE.toFloat() / longEdge)
            if (up > 1f) return scaled(w, h, up)
        }
        var scale = min(1f, MAX_EDGE.toFloat() / longEdge)
        while (true) {
            val (sw, sh) = scaled(w, h, scale)
            val tokens = tokens(sw, sh)
            if (tokens <= MAX_TOKENS) return sw to sh
            scale *= min(0.995f, sqrt(MAX_TOKENS.toFloat() / tokens))
        }
    }

    /** Size for the small view of the whole screen. */
    fun overview(w: Int, h: Int) = scaled(w, h, min(1f, OVERVIEW_EDGE.toFloat() / max(w, h)))

    private fun scaled(w: Int, h: Int, by: Float) =
        max(1, (w * by).toInt()) to max(1, (h * by).toInt())
}

/**
 * Android hands over a screenshot of a protected app as a normal success with black pixels where the
 * app was, so blocked content can only be recognised by its pure black.
 */
fun isAllBlack(pixels: Sequence<IntArray>): Boolean {
    var total = 0
    var lit = 0
    for (row in pixels) {
        total += row.size
        for (p in row) if (p and 0xFFFFFF != 0) lit++
    }
    return total > 0 && lit <= total / 1000
}

/** Moves something of [size] resting at [y] just outside [taken], on the side with room, within [top] and [bottom]. */
fun clearOf(taken: IntRange?, y: Int, size: Int, top: Int, bottom: Int): Int {
    if (taken == null || y + size <= taken.first || y > taken.last) return y
    val above = taken.first - top
    val below = bottom - taken.last - 1
    val moved = if (above > below) taken.first - size else taken.last + 1
    return moved.coerceIn(top, bottom - size)
}

/** The row for something of [size] next to the bubble at [y]: below it, else above it; null when [taken] or the screen's edge is in the way of both. */
fun beside(y: Int, bubble: Int, size: Int, gap: Int, taken: IntRange?, top: Int, bottom: Int): Int? {
    fun free(at: Int) = at >= top && at + size <= bottom && (taken == null || at + size <= taken.first || at > taken.last)
    return (y + bubble + gap).takeIf(::free) ?: (y - gap - size).takeIf(::free)
}
