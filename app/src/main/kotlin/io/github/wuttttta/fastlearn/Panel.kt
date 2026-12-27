package io.github.wuttttta.fastlearn

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WindowParams
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import kotlin.math.abs

/**
 * The answer, at the top or bottom of the screen. Drag its header to resize, swipe it towards the
 * edge to close, or shrink it to its header. The app underneath keeps working: touching it hands it the keyboard and Back.
 */
@SuppressLint("ViewConstructor")
class Panel(
    context: Context,
    private val windows: WindowManager,
    private val store: Store,
    private val onClose: () -> Unit,
    /** Tells which screen rows the panel covers now, or null when it is closed. */
    private val onMoved: (IntRange?) -> Unit,
) : OverlayRoot(context, onClose) {

    private val params = overlayParams(
        WindowParams.MATCH_PARENT, 0,
        WindowParams.FLAG_NOT_TOUCH_MODAL or WindowParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowParams.FLAG_ALT_FOCUSABLE_IM or WindowParams.FLAG_HARDWARE_ACCELERATED,
        "Fastlearn answer",
    )
    private val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val header = Header(context)
    private val grip = View(context)
    private val status = TextView(context)
    private val shrink = ImageView(context)
    private val close = TextView(context)
    private val notice = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val noticeText = TextView(context)
    private val noticeButton = TextView(context)
    private val webHolder = FrameLayout(context)
    private var web: WebView? = null
    private var webReady = false

    private var onTop = false

    /** Small and without taking the keyboard and Back, for answers that are read aloud. */
    private var calm = false

    /** Only the header shows. */
    private var minimized = false
    private var touched = false

    /** The user is doing something with the text, so it should not close by itself. */
    val inUse get() = touched && !minimized

    /** Share of the screen height, once the user has resized it. */
    private var fraction: Float? = null
    private val pending = StringBuilder()
    private var flushQueued = false
    private val flush = Runnable {
        flushQueued = false
        if (webReady && pending.isNotEmpty()) {
            js("panel.append(${JSONObject.quote(pending.toString())})")
            pending.clear()
        }
    }

    init {
        val side = context.dpInt(18)
        status.textSize = 14f
        status.maxLines = 1
        status.ellipsize = TextUtils.TruncateAt.END
        close.apply {
            text = "✕"
            textSize = 18f
            gravity = Gravity.CENTER
            contentDescription = "Close"
            setOnClickListener { onClose() }
        }
        shrink.apply {
            setImageResource(R.drawable.ic_shrink)
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener { minimize(!minimized) }
        }
        header.apply {
            addView(grip, FrameLayout.LayoutParams(context.dpInt(36), context.dpInt(4), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = context.dpInt(8) })
            addView(status, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_VERTICAL or Gravity.START).apply { marginStart = side; marginEnd = context.dpInt(104); topMargin = context.dpInt(4) })
            addView(shrink, FrameLayout.LayoutParams(context.dpInt(48), context.dpInt(48), Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = context.dpInt(48) })
            addView(close, FrameLayout.LayoutParams(context.dpInt(48), context.dpInt(48), Gravity.CENTER_VERTICAL or Gravity.END))
        }
        noticeText.textSize = 16f
        noticeButton.apply {
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            minHeight = context.dpInt(48)
            setPadding(context.dpInt(22), 0, context.dpInt(22), 0)
            background = GradientDrawable().apply {
                cornerRadius = context.dp(24f)
                setColor(Palette.ACCENT)
            }
        }
        notice.apply {
            setPadding(side, context.dpInt(4), side, context.dpInt(12))
            addView(noticeText)
            addView(noticeButton, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = context.dpInt(12) })
        }
        card.addView(header, LinearLayout.LayoutParams(MATCH, context.dpInt(52)))
        card.addView(notice, LinearLayout.LayoutParams(MATCH, WRAP))
        card.addView(webHolder, LinearLayout.LayoutParams(MATCH, 0, 1f))
        card.clipToOutline = true
        // Where the window reaches under the navigation bar, the text stops above it.
        val edge = context.dpInt(1)
        setOnApplyWindowInsetsListener { _, insets ->
            card.setPadding(edge, edge, edge, edge + insets.getInsets(WindowInsets.Type.navigationBars()).bottom)
            insets
        }
        addView(card, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    /** Loads the page that renders answers. Takes a moment, so it is done while the user marks. */
    fun prepare() {
        if (web == null) web = createWeb()
    }

    /** Frees the page's memory. The next [prepare] or [open] brings it back. */
    fun release() {
        web?.let {
            webHolder.removeView(it)
            it.destroy()
        }
        web = null
        webReady = false
    }

    fun open(atTop: Boolean, calm: Boolean = false) {
        onTop = atTop
        this.calm = calm
        touched = false
        minimized = calm && store.answersMinimized
        pending.clear()
        prepare()
        js("panel.clear()")
        paint()
        setNotice(null)
        setStatus("Looking at it…")
        setContentVisible(true)
        takeKeys(!calm)
        place()
        addTo(windows, params)
        reportPlace()
    }

    fun hide() {
        removeFrom(windows)
        onMoved(null)
    }

    fun setStatus(text: String) {
        status.text = text
    }

    fun append(piece: String) {
        pending.append(piece)
        if (!flushQueued) {
            flushQueued = true
            postDelayed(flush, 40)
        }
    }

    /** The choice is remembered for answers that are read aloud; the others are useless without their text. */
    private fun minimize(on: Boolean) {
        minimized = on
        if (calm) store.answersMinimized = on
        refresh()
        if (on) takeKeys(false)
    }

    fun setNotice(text: String?, button: String? = null, onClick: () -> Unit = {}) {
        if (text != null && minimized) { // a message has to be seen, but doesn't change the choice
            minimized = false
            refresh()
        }
        notice.visibility = if (text == null) GONE else VISIBLE
        noticeText.text = text
        noticeButton.visibility = if (button == null) GONE else VISIBLE
        noticeButton.text = button
        noticeButton.setOnClickListener { onClick() }
    }

    /** After a rotation or a light/dark change. */
    fun refresh() {
        paint()
        place()
        if (onScreen) {
            windows.updateViewLayout(this, params)
            reportPlace()
        }
    }

    private fun place() {
        params.gravity = if (onTop) Gravity.TOP else Gravity.BOTTOM
        val bounds = windows.currentWindowMetrics.bounds
        val usual = when {
            calm -> CALM_FRACTION
            bounds.width() > bounds.height() -> LANDSCAPE_FRACTION
            else -> PORTRAIT_FRACTION
        }
        params.height = if (minimized) context.dpInt(STRIP) else (available() * (fraction ?: usual)).toInt()
        shrink.rotation = if (minimized != onTop) 180f else 0f
        shrink.contentDescription = if (minimized) "Show the text" else "Hide the text"
    }

    private fun reportPlace() {
        val metrics = windows.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        val bottom = metrics.bounds.height()
        onMoved(if (onTop) 0..bars.top + params.height else bottom - bars.bottom - params.height..bottom)
    }

    private fun available(): Int {
        val metrics = windows.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
        return metrics.bounds.height() - bars.top - bars.bottom
    }

    private fun takeKeys(on: Boolean) {
        val flag = WindowParams.FLAG_NOT_FOCUSABLE
        val flags = if (on) params.flags and flag.inv() else params.flags or flag
        if (flags == params.flags) return
        params.flags = flags
        if (onScreen) windows.updateViewLayout(this, params)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> {
                takeKeys(false)
                return true
            }
            MotionEvent.ACTION_DOWN -> {
                touched = true
                takeKeys(true)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun paint() {
        val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val r = context.dp(18f)
        card.background = GradientDrawable().apply {
            setColor(if (dark) 0xFF211F1D.toInt() else 0xFFFBF9F6.toInt())
            setStroke(context.dpInt(1), if (dark) 0xFF47413B.toInt() else 0xFFDDD5CB.toInt())
            cornerRadius = r
        }
        val text = if (dark) 0xFFECE7E1.toInt() else 0xFF24211E.toInt()
        val soft = if (dark) 0xFFA79F96.toInt() else 0xFF6B645D.toInt()
        status.setTextColor(soft)
        shrink.imageTintList = ColorStateList.valueOf(soft)
        close.setTextColor(soft)
        noticeText.setTextColor(text)
        grip.background = GradientDrawable().apply {
            cornerRadius = context.dp(2f)
            setColor(if (dark) 0xFF5A534C.toInt() else 0xFFCFC6BB.toInt())
        }
        js("panel.dark($dark)")
    }

    private fun js(code: String) {
        if (webReady) web?.evaluateJavascript(code, null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWeb() = WebView(context).apply {
        setBackgroundColor(0)
        settings.apply {
            javaScriptEnabled = true
            blockNetworkLoads = true // it only ever shows files from inside the app
            allowFileAccess = false
            allowContentAccess = false
        }
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                webReady = true
                paint()
                flush.run()
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                release()
                if (onScreen) onClose()
                return true
            }
        }
        webHolder.addView(this, FrameLayout.LayoutParams(MATCH, MATCH))
        loadUrl("file:///android_asset/panel/panel.html")
    }

    /** The strip above the answer: drag to resize, fling or drag to the edge to close. */
    private inner class Header(context: Context) : FrameLayout(context) {
        private var velocity: VelocityTracker? = null
        private var downY = 0f
        private var startHeight = 0
        private var moved = 0f

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            // The window moves under the finger, so only raw screen coordinates are steady.
            val steady = MotionEvent.obtain(event).apply { setLocation(event.rawX, event.rawY) }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    velocity = VelocityTracker.obtain()
                    downY = event.rawY
                    startHeight = params.height
                    moved = 0f
                }
                // The last stretch of a quick swipe can arrive only with the finger lifting.
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    moved = event.rawY - downY
                    val height = startHeight + if (onTop) moved else -moved
                    params.height = height.toInt().coerceIn(context.dpInt(52), available())
                    windows.updateViewLayout(this@Panel, params)
                }
            }
            velocity?.addMovement(steady)
            steady.recycle()
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) release()
            return true
        }

        private fun release() {
            val speed = velocity?.run { computeCurrentVelocity(1000); yVelocity } ?: 0f
            velocity?.recycle()
            velocity = null
            val towardsEdge = if (onTop) -speed else speed
            val size = params.height.toFloat() / available()
            when {
                abs(moved) < ViewConfiguration.get(context).scaledTouchSlop -> if (minimized) minimize(false) else refresh()
                towardsEdge > context.dp(900f) || !minimized && size < CLOSE_FRACTION ->
                    this@Panel.post { onClose() } // not from inside this window's own touch event
                minimized && params.height <= startHeight -> refresh()
                else -> {
                    fraction = size.coerceIn(MIN_FRACTION, 1f)
                    minimize(false)
                }
            }
        }
    }

    private companion object {
        const val MATCH = WindowParams.MATCH_PARENT
        const val WRAP = WindowParams.WRAP_CONTENT
        const val PORTRAIT_FRACTION = 0.45f
        const val LANDSCAPE_FRACTION = 0.6f
        const val STRIP = 54
        const val CALM_FRACTION = 0.3f
        const val MIN_FRACTION = 0.2f
        const val CLOSE_FRACTION = 0.13f
    }
}
