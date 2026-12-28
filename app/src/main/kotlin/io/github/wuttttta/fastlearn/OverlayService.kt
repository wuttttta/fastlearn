package io.github.wuttttta.fastlearn

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import okhttp3.Call
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Runs the whole flow: bubble, hands-free session, capture, marking, answer. It is an accessibility service because that
 * is the only way to take a screenshot without a system prompt each time; it asks for no events, no
 * screen text and no gestures.
 */
class OverlayService : AccessibilityService(), Session.Host {

    private val main = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()
    private val claude = Claude()
    private lateinit var store: Store
    private lateinit var windows: WindowManager
    private lateinit var overlayContext: Context
    private lateinit var bubble: Bubble
    private lateinit var micSwitch: MicSwitch
    private lateinit var panel: Panel

    private var ready = false
    private var locked = false
    private var marker: Marker? = null
    private var session: Session? = null
    private lateinit var notetaker: Notetaker
    private lateinit var website: Website
    /** Keeps the subject of the session in step with the website. */
    private var following: AutoCloseable? = null

    /** Goes up with every new question, so late results of an abandoned one are dropped. */
    private var turn = 0
    private var capturing = false
    /** A session is about to end for marking: its windows stay blank. */
    private var leaving = false
    private var call: Call? = null

    private val freePanel = Runnable { panel.release() }

    /** Android doesn't announce every unlock, so while the screen is on and locked this looks again. */
    private val checkLock = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            if (!ready || !locked) return
            if (!keyguardLocked()) {
                setLocked(false)
            } else if (getSystemService(PowerManager::class.java).isInteractive) {
                main.postDelayed(this, 1000)
            }
        }
    }

    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> setLocked(true)
                Intent.ACTION_USER_PRESENT -> setLocked(false)
                Intent.ACTION_SCREEN_ON -> checkLock.run()
            }
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
        if (name == Store.BUBBLE_ON) {
            main.post {
                if (ready && !store.bubbleOn) endSession()
                updateBubble()
            }
        }
    }

    override fun onServiceConnected() {
        if (ready) return
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        overlayContext = createWindowContext(display, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
        windows = overlayContext.getSystemService(WindowManager::class.java)
        store = Store(this)
        website = Website.of(this)
        notetaker = Notetaker(store.subjects, store, claude, website)
        bubble = Bubble(overlayContext, windows, store, ::onBubbleTap, ::onBubbleHold)
        micSwitch = MicSwitch(overlayContext, windows, ::onMicTap)
        bubble.micSwitch = micSwitch
        panel = Panel(overlayContext, windows, store, ::closePanel, onMoved = { bubble.keepOut = it })
        ready = true
        locked = keyguardLocked()
        registerReceiver(
            screenEvents,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            RECEIVER_NOT_EXPORTED,
        )
        store.prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        AppState.serviceConnected = true
        AppState.endSession = { main.post { if (ready) endSession() } }
        updateBubble()
        checkLock.run()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit // none are requested

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        shutDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutDown()
        background.shutdown()
        super.onDestroy()
    }

    private fun shutDown() {
        if (!ready) return
        endSession()
        ready = false
        AppState.serviceConnected = false
        AppState.endSession = null
        abandon()
        micSwitch.hide()
        bubble.hide()
        panel.hide()
        panel.release()
        main.removeCallbacksAndMessages(null)
        store.prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        unregisterReceiver(screenEvents)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!ready) return
        // The frozen picture no longer fits the screen once it has turned.
        if (marker != null || capturing) abandon()
        // The window context gets the new size right after this call.
        main.post {
            if (!ready) return@post
            bubble.settle()
            panel.refresh()
        }
    }

    private fun keyguardLocked() = getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** Nothing of the app shows on the lock screen. An open answer is back after unlocking. */
    private fun setLocked(on: Boolean) {
        locked = on
        if (on) endSession()
        if (on && (marker != null || capturing)) abandon()
        panel.visibility = if (on) View.GONE else View.VISIBLE
        updateBubble()
    }

    private fun updateBubble() {
        if (!ready) return
        if (store.bubbleOn && !locked && marker == null) {
            bubble.show()
            if (!capturing && !leaving) bubble.setContentVisible(true)
        } else {
            bubble.hide()
        }
        if (bubble.onScreen && session?.started == true) {
            micSwitch.show()
            if (!capturing && !leaving) micSwitch.setContentVisible(true)
        } else {
            micSwitch.hide()
        }
    }

    // ---- the flow ----

    /** Starts or ends a hands-free session. */
    private fun onBubbleTap() {
        if (session != null) return endSession()
        if (capturing || marker != null || locked) return
        abandon()
        val problem = when {
            store.key.load() == null -> Session.noKey(store)
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> NO_PERMISSION
            !Hearing.available(this) -> NO_RECOGNITION
            else -> null
        }
        if (problem != null) {
            openPanel(atTop = false)
            showProblem(problem, retry = null)
            return
        }
        panel.hide()
        panel.prepare()
        main.removeCallbacks(freePanel)
        val learning = store.subject?.let(store.subjects::learning)
        val started = Session(this, store, claude, panel, background, this, learning)
        session = started
        following = learning?.let { website.follow(it.id) }
        ListenService.start(this, learning?.name) {
            if (session === started) {
                started.listen()
                micSwitch.on = true
                updateBubble()
            }
        }
    }

    private fun onMicTap() {
        val current = session ?: return
        current.micOn = !current.micOn
        // Without a microphone to turn on again, the session has ended itself.
        if (session !== current) return
        micSwitch.on = current.micOn
        ListenService.showMic(this, current.micOn)
    }

    private fun endSession() {
        val ending = session ?: return
        session = null
        ending.close()
        following?.close()
        following = null
        ListenService.stop(this)
        bubble.state = Bubble.State.OFF
        closePanel()
        ending.learning?.let { notetaker.update(it.id) }
    }

    // What the session needs from here:

    override fun photograph(result: (ByteArray?) -> Unit) {
        val asking = session
        if (capturing || locked) return result(null)
        capturing = true
        blankOwnWindows {
            if (session !== asking) return@blankOwnWindows
            capture(mayRetry = true, { session === asking }) { got ->
                capturing = false
                updateBubble()
                if (panel.onScreen && !leaving) panel.setContentVisible(true)
                if (got !is Capture.Done) return@capture result(null)
                background.execute {
                    val picture = Pictures.detail(got.screen, null)
                    main.post { if (session === asking) result(picture) }
                }
            }
        }
    }

    override fun openAnswer() = openPanel(atTop = false, calm = true)

    override fun hideAnswer() = panel.hide()

    override fun notesWritten() {
        AppState.subjectsChanged()
        session?.learning?.let { website.changed(it.id, now = true) }
    }

    override fun showState(state: Bubble.State) {
        bubble.state = state
    }

    override fun endSession(why: Problem?) {
        endSession()
        if (why == null) return
        openPanel(atTop = false)
        showProblem(why, retry = null)
    }

    /** One question about a part of the screen, by drawing a box around it. Ends a session. */
    private fun onBubbleHold() {
        if (marker != null || locked || leaving) return
        if (session == null) return startMarking()
        // Android may still show a window for a moment after it was removed, and it would be in the picture.
        // So the session's windows are blanked first, and go once the display shows them blank.
        leaving = true
        blankOwnWindows {
            endSession()
            leaving = false
            startMarking()
            updateBubble() // back again if there was nothing to mark after all
        }
    }

    private fun startMarking() {
        if (!ready || marker != null || locked || capturing) return
        abandon()
        val thisTurn = turn
        val tappedAt = SystemClock.elapsedRealtime()
        main.removeCallbacks(freePanel)

        val apiKey = store.key.load()
        if (apiKey == null) {
            openPanel(atTop = false)
            showProblem(Session.noKey(store), retry = null)
            return
        }

        capturing = true
        claude.warmUp()
        blankOwnWindows {
            if (thisTurn != turn) return@blankOwnWindows
            panel.hide()
            capture(mayRetry = true, { thisTurn == turn }) { result ->
                capturing = false
                when (result) {
                    is Capture.Failed -> {
                        updateBubble()
                        openPanel(atTop = false)
                        showProblem(result.problem, retry = null)
                    }
                    is Capture.Done -> mark(result.screen, apiKey, SystemClock.elapsedRealtime() - tappedAt)
                }
            }
        }
    }

    /** Waits until the display really shows a frame without the bubble and the panel. */
    private fun blankOwnWindows(then: () -> Unit) {
        val shown = listOf(bubble, micSwitch, panel).filter { it.onScreen }
        var left = shown.size
        var finished = false
        fun finish() {
            if (finished) return
            finished = true
            then()
        }
        if (left == 0) return finish()
        shown.forEach { root -> root.blank { if (--left == 0) finish() } }
        main.postDelayed({ finish() }, 250)
    }

    private sealed interface Capture {
        class Done(val screen: Bitmap) : Capture
        class Failed(val problem: Problem) : Capture
    }

    private fun capture(mayRetry: Boolean, wanted: () -> Boolean, result: (Capture) -> Unit) {
        fun report(capture: Capture) = main.post { if (ready && wanted()) result(capture) }
        val callback = object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                val buffer = screenshot.hardwareBuffer
                val screen = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                    ?.copy(Bitmap.Config.ARGB_8888, false)
                buffer.close()
                report(
                    when {
                        screen == null -> Capture.Failed(CAPTURE_FAILED)
                        Pictures.isBlocked(screen, appArea(screen)) -> Capture.Failed(PROTECTED)
                        else -> Capture.Done(screen)
                    },
                )
            }

            override fun onFailure(errorCode: Int) {
                Log.w(TAG, "screenshot failed: $errorCode")
                if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && mayRetry) {
                    main.postDelayed({ if (ready && wanted()) capture(false, wanted, result) }, 400)
                } else {
                    report(Capture.Failed(if (errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) PROTECTED else CAPTURE_FAILED))
                }
            }
        }
        takeScreenshot(Display.DEFAULT_DISPLAY, background, callback)
    }

    /** The screen without the status and navigation bars, which stay visible over protected apps. */
    private fun appArea(screen: Bitmap): Box {
        val bars = windows.maximumWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        return Box(bars.left, bars.top, screen.width - bars.right, screen.height - bars.bottom)
    }

    private fun mark(screen: Bitmap, apiKey: String, captureMs: Long) {
        val view = Marker(
            overlayContext, windows, screen,
            onMarked = { box ->
                closeMarker()
                ask(screen, box, apiKey, captureMs)
            },
            onCancel = { abandon() },
        )
        marker = view
        updateBubble()
        view.show()
        view.post { panel.prepare() }
    }

    private fun ask(screen: Bitmap, box: Box?, apiKey: String, captureMs: Long) {
        val thisTurn = turn
        val liftedAt = SystemClock.elapsedRealtime()
        openPanel(panelGoesOnTop(box, screen.height))
        background.execute {
            if (box != null && Pictures.isBlocked(screen, box)) {
                main.post { if (thisTurn == turn) showProblem(PROTECTED_PART, retry = null) }
                return@execute
            }
            val language = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH)
            val body = Claude.body(
                language, Pictures.detail(screen, box), box?.let { Pictures.overview(screen, it) },
                store.subject?.let(store.subjects::learning),
            )
            main.post { if (ready && thisTurn == turn) send(apiKey, body, captureMs, liftedAt) }
        }
    }

    private fun send(apiKey: String, body: String, captureMs: Long, liftedAt: Long) {
        val thisTurn = turn
        val prepareMs = SystemClock.elapsedRealtime() - liftedAt
        val network = networkName()
        var gotText = false

        fun onMain(action: () -> Unit) = main.post { if (ready && thisTurn == turn) action() }
        val retry = {
            abandonCall()
            openPanel(panelIsOnTop)
            send(apiKey, body, 0, SystemClock.elapsedRealtime())
        }

        call = claude.ask(apiKey, body, object : Claude.Listener {
            override fun onStarted() = post { panel.setStatus("Thinking…") }

            override fun onText(piece: String) = post {
                if (!gotText) {
                    gotText = true
                    val timing = Timing(
                        System.currentTimeMillis(), network, captureMs, prepareMs,
                        SystemClock.elapsedRealtime() - liftedAt, body.length / 1024,
                    )
                    store.addTiming(timing)
                    Log.i(TAG, "first word: $timing")
                    panel.setStatus("First word after ${seconds(timing.waited)} · $network")
                }
                panel.append(piece)
            }

            override fun onDone(note: String?) = post {
                when {
                    note != null -> panel.setNotice(note)
                    !gotText -> showProblem(Problem("Claude sent an empty answer."), retry)
                }
            }

            override fun onProblem(problem: Problem) = post { showProblem(problem, retry) }

            private fun post(action: () -> Unit) {
                onMain(action)
            }
        })
    }

    private var panelIsOnTop = false

    private fun openPanel(atTop: Boolean, calm: Boolean = false) {
        panelIsOnTop = atTop
        main.removeCallbacks(freePanel)
        panel.open(atTop, calm)
        updateBubble()
    }

    override fun showProblem(problem: Problem, retry: (() -> Unit)?) {
        Log.i(TAG, "problem: ${problem.text}")
        panel.setStatus("Fastlearn")
        when {
            problem.needsApp -> panel.setNotice(problem.text, "Open Fastlearn") {
                closePanel()
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            retry != null -> panel.setNotice(problem.text, "Try again", retry)
            else -> panel.setNotice(problem.text)
        }
    }

    private fun closePanel() {
        session?.hush()
        abandon()
        panel.hide()
        main.removeCallbacks(freePanel)
        main.postDelayed(freePanel, PANEL_KEPT_MS)
    }

    private fun closeMarker() {
        marker?.hide()
        marker = null
        updateBubble()
    }

    private fun abandonCall() {
        turn++
        call?.cancel()
        call = null
    }

    /** Drops whatever is going on and gives the screen back. */
    private fun abandon() {
        abandonCall()
        capturing = false
        closeMarker()
    }

    override fun networkName(): String {
        val manager = getSystemService(ConnectivityManager::class.java)
        val now = manager.getNetworkCapabilities(manager.activeNetwork) ?: return "offline"
        return when {
            now.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            now.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            else -> "other network"
        }
    }

    private companion object {
        const val TAG = "Fastlearn"
        const val PANEL_KEPT_MS = 10 * 60 * 1000L

        val NO_PERMISSION = Problem("Fastlearn needs the microphone permission to hear your questions.", needsApp = true)
        val NO_RECOGNITION = Problem("This phone can't turn speech into text by itself, and Fastlearn doesn't send your voice anywhere. You can still hold the bubble and mark a part of the screen.")
        val CAPTURE_FAILED = Problem("Android could not take the screenshot. Try again in a moment.")
        val PROTECTED = Problem("This app blocks screenshots, so there is nothing to explain. Banking apps, some video apps and private browser tabs do this. Nothing was sent.")
        val PROTECTED_PART = Problem("The part you marked came out completely black, so the app is probably protecting it from screenshots. Nothing was sent.")
    }
}

fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.1f s", ms / 1000.0)
