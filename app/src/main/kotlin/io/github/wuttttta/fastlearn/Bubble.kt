package io.github.wuttttta.fastlearn

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WindowParams
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.hypot

/** The floating button: tap to start or stop listening, hold to mark a part, drag to move. It settles on the nearer side of the screen. */
@SuppressLint("ViewConstructor")
class Bubble(
    context: Context,
    private val windows: WindowManager,
    private val store: Store,
    private val onTap: () -> Unit,
    private val onHold: () -> Unit,
) : OverlayRoot(context, null) {

    private val size = context.dpInt(48)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val params = overlayParams(
        size, size,
        WindowParams.FLAG_NOT_FOCUSABLE or WindowParams.FLAG_LAYOUT_IN_SCREEN or WindowParams.FLAG_LAYOUT_NO_LIMITS,
        "Fastlearn bubble",
    ).coverWholeScreen().apply { gravity = Gravity.TOP or Gravity.LEFT }

    /** Screen rows taken by the answer panel. The bubble rests outside them so it stays reachable. */
    var keepOut: IntRange? = null
        set(rows) {
            field = rows
            settle()
        }

    /** Goes wherever the bubble goes. */
    var micSwitch: MicSwitch? = null

    /** What a hands-free session is doing, shown by the bubble's colour. */
    enum class State(val color: Int, val says: String) {
        OFF(Palette.ACCENT, "Fastlearn: start listening"),
        LISTENING(0xFF2F7D6B.toInt(), "Fastlearn is listening"),
        HEARING(0xFF1FA98A.toInt(), "Fastlearn hears you"),
        THINKING(0xFFB98A1E.toInt(), "Fastlearn is thinking"),
        SPEAKING(0xFF3E6FB0.toInt(), "Fastlearn is answering"),
        MUTED(0xFF6F6B67.toInt(), "Fastlearn's microphone is off"),
    }

    var state = State.OFF
        set(now) {
            if (now == field) return
            field = now
            disc.setColor(now.color)
            contentDescription = now.says
            // Reading without touching the screen would otherwise turn it off.
            keepScreenOn = now != State.OFF
        }

    private val disc = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Palette.ACCENT)
        setStroke(context.dpInt(1), 0x66FFFFFF)
    }

    private var held = false
    private val hold = Runnable {
        held = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onHold()
    }

    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false

    init {
        val pad = context.dpInt(11)
        addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_mark)
                setPadding(pad, pad, pad, pad)
                background = disc
                alpha = 0.92f
            },
            FrameLayout.LayoutParams(size, size),
        )
        contentDescription = state.says
        isClickable = true
    }

    fun show() {
        settle()
        addTo(windows, params)
    }

    fun hide() = removeFrom(windows)

    /** Puts the bubble at its remembered place on the screen as it is now. */
    fun settle() {
        val area = safeArea()
        params.x = if (store.bubbleOnRight) area.right - size else area.left
        params.y = clearOf(keepOut, area.top + ((area.height() - size) * store.bubbleHeight).toInt(), size, area.top, area.bottom)
        place(area)
    }

    private fun place(area: Rect) {
        if (onScreen) windows.updateViewLayout(this, params)
        micSwitch?.follow(params.x, params.y, size, area, keepOut)
    }

    private fun safeArea(): Rect {
        val metrics = windows.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val b = metrics.bounds
        val margin = context.dpInt(4)
        return Rect(
            insets.left + margin, insets.top + margin,
            b.width() - insets.right - margin, b.height() - insets.bottom - margin,
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Otherwise a drag that starts at the screen edge would count as the system Back gesture.
        systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }

    override fun onInterceptTouchEvent(ev: MotionEvent) = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                startX = params.x
                startY = params.y
                dragging = false
                held = false
                postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (!dragging && !held && hypot(dx, dy) > slop) {
                    dragging = true
                    removeCallbacks(hold)
                }
                if (dragging) {
                    val area = safeArea()
                    params.x = (startX + dx.toInt()).coerceIn(area.left, area.right - size)
                    params.y = (startY + dy.toInt()).coerceIn(area.top, area.bottom - size)
                    place(area)
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                if (dragging) drop() else if (!held) performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                if (dragging) drop()
            }
        }
        return true
    }

    private fun drop() {
        dragging = false
        val area = safeArea()
        store.bubbleOnRight = params.x + size / 2 > area.centerX()
        store.bubbleHeight = ((params.y - area.top).toFloat() / (area.height() - size)).coerceIn(0f, 1f)
        settle()
    }

    override fun performClick(): Boolean {
        super.performClick()
        onTap()
        return true
    }
}
