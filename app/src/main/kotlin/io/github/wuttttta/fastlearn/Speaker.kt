package io.github.wuttttta.fastlearn

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/** Reads answers aloud with the phone's own voice, turning other sound down meanwhile. */
class Speaker(context: Context, private val onFinished: () -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val sound = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(sound).build()

    private var ready = false
    private var broken = false
    private val early = mutableListOf<String>()
    private var queued = 0
    private var answerEnded = false
    private var number = 0
    private var endedAt = 0L
    private val said = StringBuilder()
    private val giveUp = Runnable { finished() }

    /** From the first sentence of an answer until its last one has been spoken. */
    var isSpeaking = false
        private set

    /** What has just been read, including a little while afterwards: sound takes time to be recognised. */
    val recentWords get() = if (isSpeaking || SystemClock.elapsedRealtime() - endedAt < ECHO_MS) said.toString() else ""

    private val tts = TextToSpeech(context) { status -> main.post { onReady(status == TextToSpeech.SUCCESS) } }

    private fun onReady(ok: Boolean) {
        Log.i(TAG, "text to speech ready: $ok")
        ready = ok
        broken = !ok
        if (ok) {
            tts.setAudioAttributes(sound)
            if (tts.isLanguageAvailable(Locale.getDefault()) >= TextToSpeech.LANG_AVAILABLE) tts.language = Locale.getDefault()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) = Unit
                override fun onDone(id: String) = over(id)
                @Deprecated("Deprecated in Java")
                override fun onError(id: String) = over(id)
                override fun onError(id: String, errorCode: Int) = over(id)
                override fun onStop(id: String, interrupted: Boolean) = Unit
                private fun over(id: String) {
                    main.post { if (isSpeaking && id.startsWith("$number/")) { queued--; check() } }
                }
            })
            early.forEach(::send)
        } else {
            queued -= early.size
            check()
        }
        early.clear()
    }

    /** Starts a new answer, cutting off the one before. */
    fun begin() {
        stop()
        said.clear()
        answerEnded = false
    }

    fun say(sentence: String) {
        if (broken) return
        if (!isSpeaking) {
            isSpeaking = true
            audio.requestAudioFocus(focus)
        }
        said.append(sentence).append(' ')
        queued++
        if (ready) send(sentence) else early += sentence
    }

    private fun send(sentence: String) {
        if (BuildConfig.DEBUG) Log.i(TAG, "speak: $sentence")
        tts.speak(sentence, TextToSpeech.QUEUE_ADD, null, "$number/$sentence".take(60))
        // A voice that never reports back must not leave the session stuck.
        main.removeCallbacks(giveUp)
        main.postDelayed(giveUp, 10_000 + said.length * 120L)
    }

    /** No more sentences are coming for this answer. */
    fun end() {
        answerEnded = true
        check()
    }

    private fun check() {
        if (answerEnded && queued <= 0) finished()
    }

    private fun finished() {
        val wasSpeaking = isSpeaking
        silence()
        if (wasSpeaking || broken) onFinished()
    }

    fun stop() {
        if (ready && isSpeaking) tts.stop()
        silence()
        number++
        early.clear()
    }

    private fun silence() {
        main.removeCallbacks(giveUp)
        if (isSpeaking) {
            endedAt = SystemClock.elapsedRealtime()
            audio.abandonAudioFocusRequest(focus)
        }
        isSpeaking = false
        queued = 0
    }

    fun shutDown() {
        stop()
        main.removeCallbacksAndMessages(null)
        tts.shutdown()
    }

    private companion object {
        const val TAG = "Fastlearn"
        const val ECHO_MS = 2500
    }
}
