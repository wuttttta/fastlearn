package io.github.wuttttta.fastlearn

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

interface Mic {
    /** Fills [frame]; false when the microphone is gone. */
    fun read(frame: ShortArray): Boolean
    fun close()
}

/** The phone's microphone, with the phone's own sound (the answer being read) filtered out as far as it can. */
class PhoneMic : Mic {
    @SuppressLint("MissingPermission") // checked before a session starts
    private val record: AudioRecord = AudioRecord.Builder()
        .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        .setPrivacySensitive(false) // other apps may keep recording
        .setAudioFormat(
            AudioFormat.Builder().setSampleRate(SpeechGate.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
        )
        .setBufferSizeInBytes(SpeechGate.SAMPLE_RATE * 2)
        .build()

    init {
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
    }

    override fun read(frame: ShortArray): Boolean {
        var got = 0
        while (got < frame.size) {
            val n = record.read(frame, got, frame.size - got)
            if (n <= 0) return false
            got += n
        }
        return true
    }

    /** Android gives silence instead of sound when the app may not listen now. */
    val silenced get() = record.activeRecordingConfiguration?.isClientSilenced == true

    override fun close() = record.release()
}

/**
 * Listens for speech and turns it into text on the phone. The recogniser runs only while someone is
 * talking; it is fed from here, starting a moment before the speech, so the first word isn't lost.
 * Everything except the reading of the microphone happens on the main thread.
 */
class Ears(private val context: Context, private val listener: Listener) {

    interface Listener {
        /** Someone is saying something; [soFar] is what has been understood up to now. */
        fun onWords(soFar: String, startedAt: Long)
        /** They stopped. [text] is empty if it wasn't speech. The times are when the voice began and ended. */
        fun onUtterance(text: String, startedAt: Long, spokeUntil: Long)
        fun onTrouble(problem: Problem)
    }

    /** One stretch of sound. An empty array in [audio] marks its end. */
    private class Utterance {
        val audio = LinkedBlockingQueue<ByteArray>()
        val startedAt = SystemClock.elapsedRealtime() - SpeechGate.NOTICED_AFTER_MS
        @Volatile var spokeUntil = 0L
        var understood = ""
        var partial = ""
        var pipe: Array<ParcelFileDescriptor>? = null
        val text get() = "$understood $partial".trim()
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var current: Utterance? = null
    private val waiting = ArrayDeque<Utterance>()
    private var failures = 0

    /** Set to a new object for every start, so an old microphone thread knows it is over. */
    @Volatile private var running: Any? = null

    val isListening get() = running != null

    fun start() {
        if (running != null) return
        val run = Any()
        running = run
        failures = 0
        thread(name = "ears") { listen(run) }
    }

    fun stop() {
        running = null
        main.removeCallbacksAndMessages(null)
        waiting.forEach { it.audio.add(END) }
        waiting.clear()
        current?.let(::close)
        current = null
        recognizer?.destroy()
        recognizer = null
    }

    private fun listen(run: Any) {
        val mic = try {
            Hearing.mic()
        } catch (e: RuntimeException) { // UnsupportedOperation, IllegalState or Security, depending on the reason
            Log.w(TAG, "microphone: $e")
            main.post { if (running === run) listener.onTrouble(NO_MIC) }
            return
        }
        try {
            val gate = SpeechGate()
            val before = ArrayDeque<ByteArray>()
            var now: Utterance? = null
            val frame = ShortArray(SpeechGate.FRAME)
            while (running === run) {
                if (!mic.read(frame)) {
                    main.post { if (running === run) listener.onTrouble(NO_MIC) }
                    break
                }
                val bytes = ByteArray(frame.size * 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(frame)
                val change = gate.feed(frame)
                if (change == SpeechGate.Change.STARTED) {
                    val started = Utterance()
                    now = started
                    started.audio.addAll(before)
                    before.clear()
                    main.post { if (running === run) { waiting.add(started); next() } }
                }
                val speaking = now
                if (speaking == null) {
                    before.addLast(bytes)
                    if (before.size > LEAD_IN_FRAMES) before.removeFirst()
                } else {
                    speaking.audio.add(bytes)
                }
                if (change == SpeechGate.Change.ENDED && speaking != null) {
                    speaking.spokeUntil = SystemClock.elapsedRealtime() - gate.quietMs
                    speaking.audio.add(END)
                    now = null
                    main.postDelayed({ if (running === run) giveUpOn(speaking) }, PATIENCE_MS)
                }
            }
            now?.audio?.add(END)
        } finally {
            mic.close()
        }
    }

    private fun next() {
        if (current != null) return
        val utterance = waiting.removeFirstOrNull() ?: return
        current = utterance
        recognise(utterance)
    }

    private fun recognise(utterance: Utterance) {
        val pipe = ParcelFileDescriptor.createPipe()
        utterance.pipe = pipe
        val speech = recognizer ?: Hearing.recognizer(context).also { recognizer = it }
        speech.setRecognitionListener(Results(utterance))
        speech.startListening(request().putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0]))
        thread(name = "ears-pipe") {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                    while (true) {
                        val bytes = utterance.audio.take()
                        if (bytes.isEmpty()) break
                        out.write(bytes)
                    }
                }
            } catch (e: IOException) {
                // The recogniser had heard enough and closed its end.
            }
        }
    }

    private fun request() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SpeechGate.SAMPLE_RATE)
        // One session per utterance: it lasts until the audio ends, not until the first pause.
        .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)

    private fun close(utterance: Utterance) {
        utterance.audio.add(END)
        try {
            utterance.pipe?.get(0)?.close()
        } catch (e: IOException) {
            // already closed
        }
    }

    /** The recogniser never reported back. */
    private fun giveUpOn(utterance: Utterance) {
        if (current !== utterance) return
        recognizer?.cancel()
        finish(utterance)
    }

    private fun finish(utterance: Utterance) {
        if (current !== utterance) return
        current = null
        close(utterance)
        val until = utterance.spokeUntil.takeIf { it > 0 } ?: SystemClock.elapsedRealtime()
        listener.onUtterance(utterance.text, utterance.startedAt, until)
        if (isListening) next()
    }

    private inner class Results(private val utterance: Utterance) : RecognitionListener {
        private val live get() = isListening && current === utterance

        private fun text(results: Bundle?) =
            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

        override fun onPartialResults(partialResults: Bundle?) {
            val text = text(partialResults)
            if (!live || text.isBlank()) return
            failures = 0
            utterance.partial = text
            listener.onWords(utterance.text, utterance.startedAt)
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            if (!live) return
            val text = text(segmentResults)
            if (text.isNotBlank()) utterance.understood = "${utterance.understood} $text".trim()
            utterance.partial = ""
        }

        override fun onEndOfSegmentedSession() = finish(utterance)

        override fun onResults(results: Bundle?) {
            onSegmentResults(results ?: Bundle())
            finish(utterance)
        }

        override fun onError(error: Int) {
            if (!live) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> finish(utterance)
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    if (error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) recognizer?.triggerModelDownload(request())
                    listener.onTrouble(noLanguage(error))
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> listener.onTrouble(NO_MIC)
                else -> {
                    Log.w(TAG, "speech recogniser: error $error")
                    // It can fail when its process was stopped. A new one starts it again.
                    recognizer?.destroy()
                    recognizer = null
                    if (++failures < TOLERATED_FAILURES) finish(utterance) else listener.onTrouble(failing(error))
                }
            }
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private companion object {
        const val TAG = "Fastlearn"
        const val LEAD_IN_FRAMES = 30
        const val PATIENCE_MS = 5000L
        const val TOLERATED_FAILURES = 3
        val END = ByteArray(0)
        val NO_MIC = Problem("Fastlearn can't use the microphone. Check its microphone permission, and that the microphone isn't switched off in Quick Settings.")

        fun failing(error: Int) = Problem("The phone's speech recognition keeps failing (error $error), so Fastlearn stopped listening.")

        fun noLanguage(error: Int): Problem {
            val language = Locale.getDefault().displayLanguage
            return Problem(
                if (error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                    "The phone needs to download speech recognition for $language first. It has been asked to; try again in a few minutes."
                } else {
                    "This phone can't recognise $language without the internet, so Fastlearn can't listen in that language."
                },
            )
        }
    }
}
