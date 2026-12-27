package io.github.wuttttta.fastlearn

import android.content.Context
import android.graphics.PixelFormat
import android.view.KeyEvent
import android.view.SurfaceControl
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WindowParams
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/**
 * The root of an overlay window. Its content can be blanked without removing the window, and it
 * reports Back, which reaches overlays either as a key or through the back dispatcher.
 */
open class OverlayRoot(context: Context, private val onBack: (() -> Unit)?) : FrameLayout(context) {

    /** Tracked here because isAttachedToWindow only turns true with the first frame. */
    var onScreen = false
        private set

    private val backCallback = OnBackInvokedCallback { onBack?.invoke() }

    protected fun addTo(windows: WindowManager, params: WindowParams) {
        if (onScreen) windows.updateViewLayout(this, params) else windows.addView(this, params)
        onScreen = true
    }

    protected fun removeFrom(windows: WindowManager) {
        if (onScreen) windows.removeViewImmediate(this)
        onScreen = false
    }

    /** Shows or blanks everything in the window. */
    fun setContentVisible(visible: Boolean) {
        for (i in 0 until childCount) getChildAt(i).visibility = if (visible) VISIBLE else INVISIBLE
        invalidate()
    }

    /** Blanks the window and calls [done] once the blank frame is what the display is showing. */
    fun blank(done: () -> Unit) {
        setContentVisible(false)
        val surface = rootSurfaceControl
        if (surface == null) {
            done()
            return
        }
        val transaction = SurfaceControl.Transaction()
        transaction.addTransactionCommittedListener(context.mainExecutor) { done() }
        surface.applyTransactionOnDraw(transaction)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (onBack != null) {
            findOnBackInvokedDispatcher()
                ?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        }
    }

    override fun onDetachedFromWindow() {
        if (onBack != null) findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(backCallback)
        super.onDetachedFromWindow()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (onBack != null && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBack.invoke()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

/** An accessibility overlay needs no "display over other apps" permission. */
fun overlayParams(width: Int, height: Int, flags: Int, title: String) =
    WindowParams(width, height, WindowParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT).apply {
        this.title = title
    }

/** Makes the window use raw screen coordinates, ignoring system bars and the camera cutout. */
fun WindowParams.coverWholeScreen() = apply {
    fitInsetsTypes = 0
    layoutInDisplayCutoutMode = WindowParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
}

fun Context.dp(value: Float) = value * resources.displayMetrics.density
fun Context.dpInt(value: Int) = Math.round(dp(value.toFloat()))

object Palette {
    const val ACCENT = 0xFFC2613F.toInt()
}
