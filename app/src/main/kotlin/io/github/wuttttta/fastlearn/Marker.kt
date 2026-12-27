package io.github.wuttttta.fastlearn

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WindowParams
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The frozen picture of the screen, dimmed, where the user drags a box. [onMarked] gets the box in
 * image pixels, or null for the whole screen.
 */
@SuppressLint("ViewConstructor")
class Marker(
    context: Context,
    private val windows: WindowManager,
    private val image: Bitmap,
    onMarked: (Box?) -> Unit,
    onCancel: () -> Unit,
) : OverlayRoot(context, onCancel) {

    private val controls = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        addView(pill("Cancel", 0xE6333333.toInt(), onCancel))
        addView(pill("Whole screen", Palette.ACCENT) { onMarked(null) })
    }

    init {
        addView(Picture(context, onMarked), FrameLayout.LayoutParams(MATCH, MATCH))
        addView(controls, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
    }

    fun show() {
        val insets = windows.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        controls.setPadding(insets.left, 0, insets.right, insets.bottom + context.dpInt(16))
        val params = overlayParams(
            MATCH, MATCH,
            WindowParams.FLAG_LAYOUT_IN_SCREEN or WindowParams.FLAG_LAYOUT_NO_LIMITS or
                WindowParams.FLAG_ALT_FOCUSABLE_IM or WindowParams.FLAG_HARDWARE_ACCELERATED,
            "Fastlearn marking",
        ).coverWholeScreen()
        addTo(windows, params)
    }

    fun hide() = removeFrom(windows)

    private fun pill(label: String, color: Int, onClick: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 15f
        setTextColor(0xFFFFFFFF.toInt())
        gravity = Gravity.CENTER
        minHeight = context.dpInt(48)
        setPadding(context.dpInt(20), 0, context.dpInt(20), 0)
        background = GradientDrawable().apply {
            cornerRadius = context.dp(24f)
            setColor(color)
        }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { setMargins(context.dpInt(6), 0, context.dpInt(6), 0) }
    }

    private inner class Picture(context: Context, private val onMarked: (Box?) -> Unit) : View(context) {
        private val place = IntArray(2)
        private val target = RectF()
        private val box = RectF()
        private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dp(2f)
            color = 0xFFFFFFFF.toInt()
        }
        private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textAlign = Paint.Align.CENTER
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 17f, resources.displayMetrics)
            setShadowLayer(context.dp(6f), 0f, 0f, 0xFF000000.toInt())
        }
        private val smallest = context.dp(16f)
        private var startX = 0f
        private var startY = 0f
        private var active = false

        private fun map(): ScreenMap {
            getLocationOnScreen(place)
            val screen = windows.maximumWindowMetrics.bounds
            return ScreenMap(image.width, image.height, screen.width(), screen.height(), place[0], place[1])
        }

        override fun onDraw(canvas: Canvas) {
            val (l, t, r, b) = map().imageInView()
            target.set(l, t, r, b)
            canvas.drawBitmap(image, null, target, smooth)
            canvas.drawColor(DIM)
            if (active) {
                canvas.save()
                canvas.clipRect(box)
                canvas.drawBitmap(image, null, target, smooth)
                canvas.restore()
                canvas.drawRect(box, outline)
            } else {
                canvas.drawText("Drag a box around the part you mean", width / 2f, height * 0.14f, hint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    stretch(event)
                    setActive(true)
                }
                MotionEvent.ACTION_MOVE -> if (active) stretch(event)
                MotionEvent.ACTION_UP -> if (active) {
                    stretch(event)
                    if (abs(event.x - startX) < smallest || abs(event.y - startY) < smallest) {
                        setActive(false) // a stray touch, not a box
                    } else {
                        val marked = map().toImage(startX, startY, event.x, event.y)
                        post { onMarked(marked) } // this window goes away, so not from inside its touch event
                    }
                }
                MotionEvent.ACTION_CANCEL -> setActive(false)
            }
            return true
        }

        private fun setActive(on: Boolean) {
            active = on
            controls.visibility = if (on) INVISIBLE else VISIBLE
            invalidate()
        }

        private fun stretch(event: MotionEvent) {
            box.set(min(startX, event.x), min(startY, event.y), max(startX, event.x), max(startY, event.y))
            invalidate()
        }
    }

    private companion object {
        const val MATCH = WindowParams.MATCH_PARENT
        const val WRAP = WindowParams.WRAP_CONTENT
        const val DIM = 0x73000000
    }
}
