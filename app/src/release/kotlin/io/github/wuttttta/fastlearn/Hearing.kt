package io.github.wuttttta.fastlearn

import android.content.Context
import android.speech.SpeechRecognizer

/** The debug build has its own version of this file, which lets the emulator test "speak". */
object Hearing {
    fun available(context: Context) = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    fun recognizer(context: Context): SpeechRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
    fun mic(): Mic = PhoneMic()
}
