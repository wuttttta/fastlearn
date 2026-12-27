package io.github.wuttttta.fastlearn

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager.LayoutParams

/**
 * Stands in for "any app" in the emulator test. Red grows from left to right and green from top to
 * bottom, so the colours of a received picture tell exactly which part of the screen it shows. With
 * the "secure" extra it blocks screenshots like a banking app.
 */
class TargetActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("secure", false)) window.addFlags(LayoutParams.FLAG_SECURE)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        setContentView(Gradient(this))
        Log.i("FastlearnTarget", "created")
    }

    override fun onPause() {
        Log.i("FastlearnTarget", "paused")
        super.onPause()
    }

    private class Gradient(context: Context) : View(context) {
        private val red = Paint()
        private val green = Paint().apply { blendMode = android.graphics.BlendMode.PLUS }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            red.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, 0xFF000080.toInt(), 0xFFFF0080.toInt(), Shader.TileMode.CLAMP)
            green.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF000000.toInt(), 0xFF00FF00.toInt(), Shader.TileMode.CLAMP)
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawPaint(red)
            canvas.drawPaint(green)
        }
    }
}
