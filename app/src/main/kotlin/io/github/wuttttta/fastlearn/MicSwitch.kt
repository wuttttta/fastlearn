package io.github.wuttttta.fastlearn

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WindowParams
import android.widget.FrameLayout
import android.widget.ImageView

/** The small button next to the bubble during a session: turns the microphone off and on without ending the session. */
@SuppressLint("ViewConstructor")
class MicSwitch(context: Context, private val windows: WindowManager, private val onTap: () -> Unit) : OverlayRoot(context, null) {

    private val size = context.dpInt(44)
    private val gap = context.dpInt(2)
    private val params = overlayParams(
        size, size,
        WindowParams.FLAG_NOT_FOCUSABLE or WindowParams.FLAG_LAYOUT_IN_SCREEN or WindowParams.FLAG_LAYOUT_NO_LIMITS,
        "Fastlearn microphone",
    ).coverWholeScreen().apply { gravity = Gravity.TOP or Gravity.LEFT }

    private val disc = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setStroke(context.dpInt(1), 0x33000000)
    }
    private val icon = ImageView(context)

    var on = true
        set(now) {
            field = now
            show(now)
        }

    init {
        val pad = context.dpInt(8)
        icon.setPadding(pad, pad, pad, pad)
        icon.background = disc
        val edge = context.dpInt(4) // the finger gets more room than the eye sees
        addView(icon, FrameLayout.LayoutParams(size - 2 * edge, size - 2 * edge, Gravity.CENTER))
        show(on)
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            onTap()
        }
    }

    private fun show(on: Boolean) {
        disc.setColor(if (on) 0xFFFAF8F4.toInt() else 0xFFB3261E.toInt())
        icon.setImageResource(if (on) R.drawable.ic_mic else R.drawable.ic_mic_off)
        contentDescription = if (on) "Fastlearn: turn the microphone off" else "Fastlearn: turn the microphone on"
    }

    fun show() = addTo(windows, params)

    fun hide() = removeFrom(windows)

    /** Stays next to the bubble, which is [bubble] wide at [x], [y], and out of the answer panel's rows. */
    fun follow(x: Int, y: Int, bubble: Int, area: Rect, keepOut: IntRange?) {
        val row = beside(y, bubble, size, gap, keepOut, area.top, area.bottom)
        if (row != null) {
            params.x = x + (bubble - size) / 2
            params.y = row
        } else {
            params.x = if (x + bubble / 2 > area.centerX()) x - gap - size else x + bubble + gap
            params.y = y + (bubble - size) / 2
        }
        if (onScreen) windows.updateViewLayout(this, params)
    }
}
