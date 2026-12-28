package io.github.wuttttta.fastlearn

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/** Test version: the real microphone is opened, but the words come from the test. */
object Hearing {
    fun available(context: Context) = true
    fun recognizer(context: Context): SpeechRecognizer =
        SpeechRecognizer.createSpeechRecognizer(context, ComponentName(context, FakeRecognition::class.java))

    fun mic(): Mic = object : Mic {
        private val real = PhoneMic()
        private var frames = 0
        override fun read(frame: ShortArray): Boolean {
            val ok = real.read(frame)
            if (++frames == 100) Log.i("FastlearnTest", "microphone works: $ok, silenced: ${real.silenced}")
            val loud = SystemClock.elapsedRealtime() < TestSpeech.talkingUntil
            for (i in frame.indices) frame[i] = if (loud) (if (i % 2 == 0) 2000 else -2000) else 0
            return ok
        }
        override fun close() {
            real.close()
            Log.i("FastlearnTest", "microphone closed")
        }
    }
}

/** adb shell am broadcast -n .../.TestSpeech --es say "what is this" */
class TestSpeech : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        words = intent.getStringExtra("say").orEmpty()
        talkingUntil = SystemClock.elapsedRealtime() + 1500
    }

    companion object {
        @Volatile var words = ""
        @Volatile var talkingUntil = 0L
    }
}

/** Adds files/<name> to the chosen subject, as if it had been picked. Android's file picker is hard to drive in a test. */
class TestImport : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = Store(context)
        Import.start(context, store.subjects, store.subject!!, Uri.fromFile(File(context.filesDir, intent.getStringExtra("name")!!)))
    }
}

/** Reads the audio it is given to the end, as a real recogniser does, then "recognises" the test's words. */
class FakeRecognition : RecognitionService() {
    override fun onStartListening(intent: Intent, callback: Callback) {
        val pipe = intent.getParcelableExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, ParcelFileDescriptor::class.java)
        fun result(text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }
        thread {
            var bytes = 0
            var partial = false
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { audio ->
                val chunk = ByteArray(3200)
                while (true) {
                    val n = audio.read(chunk)
                    if (n < 0) break
                    bytes += n
                    if (!partial && bytes > 24_000 && TestSpeech.words.isNotEmpty() && TestSpeech.words != "error") {
                        partial = true
                        callback.partialResults(result(TestSpeech.words.split(' ').take(4).joinToString(" ")))
                    }
                }
            }
            Log.i("FastlearnTest", "recogniser got $bytes bytes")
            if (TestSpeech.words.isEmpty()) {
                callback.error(SpeechRecognizer.ERROR_NO_MATCH)
            } else if (TestSpeech.words == "error") {
                callback.error(SpeechRecognizer.ERROR_SERVER)
            } else {
                callback.segmentResults(result(TestSpeech.words))
                callback.endOfSegmentedSession()
            }
        }
    }

    override fun onCancel(callback: Callback) = Unit
    override fun onStopListening(callback: Callback) = Unit
}
