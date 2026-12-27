package io.github.wuttttta.fastlearn

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import java.io.ByteArrayOutputStream

/** Turns a capture into the JPEGs that are sent. Everything stays in memory. */
object Pictures {

    fun detail(screen: Bitmap, box: Box?): ByteArray {
        val part = if (box == null) screen else Bitmap.createBitmap(screen, box.left, box.top, box.width, box.height)
        val (w, h) = ImageSize.detail(part.width, part.height)
        return jpeg(Bitmap.createScaledBitmap(part, w, h, true), 90)
    }

    fun overview(screen: Bitmap, box: Box): ByteArray {
        val (w, h) = ImageSize.overview(screen.width, screen.height)
        val small = Bitmap.createScaledBitmap(screen, w, h, true).copy(Bitmap.Config.ARGB_8888, true)
        val sx = w.toFloat() / screen.width
        val sy = h.toFloat() / screen.height
        val pen = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = 0xFFFF0000.toInt()
        }
        Canvas(small).drawRect(box.left * sx - 2, box.top * sy - 2, box.right * sx + 2, box.bottom * sy + 2, pen)
        return jpeg(small, 80)
    }

    /** Looks at every [STEP]th row between [top] and [bottom]. */
    fun isBlocked(screen: Bitmap, box: Box): Boolean = isAllBlack(
        (box.top until box.bottom step STEP).asSequence().map { y ->
            IntArray(box.width).also { screen.getPixels(it, 0, box.width, box.left, y, box.width, 1) }
        },
    )

    private fun jpeg(bitmap: Bitmap, quality: Int) =
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    private const val STEP = 6
}
