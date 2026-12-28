package io.github.wuttttta.fastlearn

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import okhttp3.Call
import java.util.Locale
import java.util.concurrent.Executor

/**
 * One hands-free session. The user reads and just talks; when words are heard, the screen is
 * photographed, and the answer is read aloud and shown. Everything happens on the main thread.
 */
class Session(
    context: Context,
    private val store: Store,
    private val claude: Claude,
    private val panel: Panel,
    private val background: Executor,
    private val host: Host,
    /** The subject as it is when the session starts; null for none. */
    val learning: Learning?,
) : Ears.Listener {

    interface Host {
        /** A JPEG of the screen without the bubble and the panel; null when it can't be had. */
        fun photograph(result: (ByteArray?) -> Unit)
        fun openAnswer()
        fun hideAnswer()
        fun showProblem(problem: Problem, retry: (() -> Unit)?)
        fun showState(state: Bubble.State)
        fun networkName(): String
        /** Claude wrote on the subject's notes page. */
        fun notesWritten()
        /** The session can't go on, or nobody has asked anything for a long time (null). */
        fun endSession(why: Problem?)
    }

    private class Look {
        var ready = false
        var picture: ByteArray? = null
        var then: (() -> Unit)? = null
    }

    private class Answer(val question: String) {
        val filter = SkipFilter()
        val writing = WriteFilter()
        val sentences = SentenceFeed()
        /** Everything Claude sent, for the conversation: it has to see that it really wrote what it says it did. */
        val raw = StringBuilder()
        val text = StringBuilder()
        var call: Call? = null
        var wrote = false
        /** Changes to the notes page that could not be made. */
        var missed = 0
    }

    private val main = Handler(Looper.getMainLooper())
    private val ears = Ears(context, this)
    private val speaker = Speaker(context, ::onReadAloud)
    private val talk = Conversation()
    private var open = true
    var started = false
        private set
    private var hearing = false

    /** The picture taken when the current words began. */
    private var look: Look? = null
    /** The question being answered, until its last word has arrived. */
    private var answer: Answer? = null

    private val closeAnswer = object : Runnable {
        override fun run() {
            if (panel.inUse) main.postDelayed(this, ANSWER_KEPT_MS) else host.hideAnswer()
        }
    }
    private val idle = Runnable { host.endSession(null) }

    /** With the microphone off nothing is heard, but the session and an answer under way go on. */
    var micOn = true
        set(on) {
            if (!open || on == field) return
            field = on
            look = null
            hearing = false
            if (on) ears.start() else ears.stop()
            stayAwake()
            showState()
        }

    fun listen() {
        if (!open) return
        claude.warmUp()
        if (learning != null) {
            val key = store.key.load()
            background.execute { if (key != null) claude.readAhead(key, Claude.readAheadBody(language(), learning)) }
        }
        ears.start()
        started = true
        stayAwake()
        showState()
    }

    fun close() {
        open = false
        answer?.call?.cancel()
        answer = null
        ears.stop()
        speaker.shutDown()
        main.removeCallbacksAndMessages(null)
    }

    /** Stops answering but goes on listening. */
    fun hush() {
        cut()
        showState()
    }

    private fun stayAwake() {
        main.removeCallbacks(idle)
        main.postDelayed(idle, IDLE_MS)
    }

    private fun showState() = host.showState(
        when {
            hearing -> Bubble.State.HEARING
            speaker.isSpeaking -> Bubble.State.SPEAKING
            answer != null -> Bubble.State.THINKING
            !micOn -> Bubble.State.MUTED
            else -> Bubble.State.LISTENING
        },
    )

    // ---- listening ----

    override fun onWords(soFar: String, startedAt: Long) {
        if (isEcho(soFar, speaker.wordsDuring(startedAt))) return
        if (speaker.isSpeaking && (isStop(soFar) || soFar.trim().contains(' '))) cut()
        if (look == null) {
            look = photograph()
            claude.warmUp()
        }
        hearing = true
        showState()
    }

    override fun onUtterance(text: String, startedAt: Long, spokeUntil: Long) {
        val seen = look
        look = null
        hearing = false
        if (BuildConfig.DEBUG) Log.i(TAG, "heard: $text")
        when {
            text.isBlank() || isEcho(text, speaker.wordsDuring(startedAt)) -> Unit
            isStop(text) -> cut()
            else -> {
                stayAwake()
                // Someone who pauses in the middle of a question goes on with it, rather than asking a new one.
                val question = answer?.takeIf { it.text.isEmpty() }?.let { "${it.question} $text" } ?: text
                cut()
                val picture = seen ?: photograph()
                picture.then = { ask(question, picture.picture, spokeUntil) }
                if (picture.ready) picture.then?.invoke()
            }
        }
        showState()
    }

    override fun onTrouble(problem: Problem) = host.endSession(problem)

    private fun photograph() = Look().also { look ->
        host.photograph { picture ->
            look.picture = picture
            look.ready = true
            if (open) look.then?.invoke()
        }
    }

    // ---- answering ----

    private fun ask(question: String, picture: ByteArray?, spokeUntil: Long) {
        cut()
        val key = store.key.load() ?: return host.endSession(noKey(store))
        val now = Answer(question)
        answer = now
        showState()
        val language = language()
        val earlier = talk.messages()
        background.execute {
            // As it is now: it may have been edited on the website a moment ago.
            val current = learning?.let { store.subjects.learning(it.id) ?: it }
            val body = Claude.spokenBody(language, earlier, question, picture, current)
            main.post { if (open && answer === now) send(now, key, body, picture, spokeUntil) }
        }
    }

    private fun send(now: Answer, key: String, body: String, picture: ByteArray?, spokeUntil: Long) {
        val sentAfter = SystemClock.elapsedRealtime() - spokeUntil
        val network = host.networkName()
        fun post(action: () -> Unit) {
            main.post { if (open && answer === now) action() }
        }
        val retry = { ask(now.question, picture, SystemClock.elapsedRealtime()) }

        now.call = claude.ask(key, body, object : Claude.Listener {
            override fun onText(piece: String) = post {
                now.raw.append(piece)
                val passed = now.filter.add(piece)
                show(if (learning == null) passed else now.writing.add(passed))
                carryOut(now.writing.writes())
            }

            private fun show(visible: String) {
                if (visible.isEmpty() || now.text.isEmpty() && visible.isBlank()) return
                if (now.text.isEmpty()) {
                    val timing = Timing(
                        System.currentTimeMillis(), network, 0, sentAfter,
                        SystemClock.elapsedRealtime() - spokeUntil, body.length / 1024,
                    )
                    store.addTiming(timing)
                    Log.i(TAG, "first word: $timing")
                    main.removeCallbacks(closeAnswer)
                    host.openAnswer()
                    panel.setStatus("“${now.question}”")
                    speaker.begin()
                }
                now.text.append(visible)
                panel.append(visible)
                now.sentences.add(visible).forEach(speaker::say)
                showState()
            }

            override fun onDone(note: String?) = post {
                if (learning != null && !now.filter.skipped) show(now.writing.end())
                if (now.text.isEmpty() && now.wrote) show("It's in your notes.")
                answer = null
                when {
                    now.filter.skipped -> if (BuildConfig.DEBUG) Log.i(TAG, "not meant for Claude")
                    now.text.isEmpty() -> fail(Problem(note ?: "Claude sent an empty answer."), retry)
                    else -> {
                        keep(now)
                        (note ?: MISSED.takeIf { now.missed > 0 })?.let { panel.setNotice(it) }
                        now.sentences.end().forEach(speaker::say)
                        speaker.end()
                        // An answer that is only a formula has nothing to read aloud.
                        if (!speaker.isSpeaking) onReadAloud()
                    }
                }
                showState()
            }

            override fun onProblem(problem: Problem) = post {
                keep(now)
                answer = null
                if (problem.needsKey) host.endSession(problem) else fail(problem, retry)
            }
        })
    }

    /** Does to the notes page what Claude was asked to do. */
    private fun carryOut(writes: List<Write>) {
        if (writes.isEmpty() || learning == null) return
        val failed = store.subjects.write(learning.id, writes)
        Log.i(TAG, "notes page: ${writes.size - failed} of ${writes.size} changes made")
        answer?.wrote = true
        answer?.let { it.missed += failed }
        host.notesWritten()
    }

    /** Nobody may be looking at the panel, so a problem is said as well. */
    private fun fail(problem: Problem, retry: () -> Unit) {
        main.removeCallbacks(closeAnswer)
        host.openAnswer()
        host.showProblem(problem, retry)
        speaker.begin()
        speaker.say(problem.text)
        speaker.end()
        showState()
    }

    private fun onReadAloud() {
        if (!open) return
        main.removeCallbacks(closeAnswer)
        main.postDelayed(closeAnswer, ANSWER_KEPT_MS)
        showState()
    }

    /** Interrupts the answer. What was said of it stays part of the conversation. */
    private fun cut() {
        answer?.let {
            it.call?.cancel()
            keep(it)
        }
        answer = null
        val wasSpeaking = speaker.isSpeaking
        speaker.stop()
        if (wasSpeaking) onReadAloud()
    }

    private fun keep(answer: Answer) {
        if (answer.text.isEmpty()) return
        talk.add(answer.question, answer.raw.toString())
        if (learning != null) store.subjects.remember(learning.id, answer.question, answer.text.toString())
    }

    private fun language() = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH)

    companion object {
        private const val TAG = "Fastlearn"
        private const val ANSWER_KEPT_MS = 20_000L
        private const val IDLE_MS = 30 * 60 * 1000L
        private const val MISSED = "Claude tried to change something in your notes that isn't there in exactly those words, so your notes stayed as they were."

        fun noKey(store: Store) = Problem(
            store.key.trouble?.let {
                "Your API key is saved, but Android can't open it right now ($it). Try again, or restart the phone. If that doesn't help, enter the key again."
            } ?: "Add your Claude API key first. You only do this once.",
            needsKey = true,
        )
    }
}
