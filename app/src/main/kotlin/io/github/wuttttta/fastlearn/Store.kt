package io.github.wuttttta.fastlearn

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Live state shared between the service and the app's screen; both run in the same process. */
object AppState {
    var serviceConnected by mutableStateOf(false)

    /** Goes up whenever a subject changes, so the app's screen shows it. */
    var subjectsVersion by mutableIntStateOf(0)
        private set

    fun subjectsChanged() {
        subjectsVersion++
    }

    /** Ends the hands-free session, if there is one. Set by the service. */
    var endSession: (() -> Unit)? = null
}

/** A secret, such as the API key, encrypted with a key that never leaves the Android Keystore. */
class KeyBox(private val prefs: SharedPreferences, private val name: String = "api_key") {

    fun has() = prefs.contains(name)

    /** Why a key that is saved could not be opened by the last [load]; null when all is well. */
    var trouble: String? = null
        private set

    fun save(apiKey: String) {
        val cipher = Cipher.getInstance(TRANSFORM)
        // Always a new one, so entering the key again works even when the old one is broken.
        cipher.init(Cipher.ENCRYPT_MODE, newWrappingKey())
        val sealed = cipher.iv + cipher.doFinal(apiKey.toByteArray())
        prefs.edit().putString(name, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
    }

    /** Null when there is none, or when the Keystore can't open it: then [trouble] says why. */
    fun load(): String? {
        trouble = null
        val sealed = Base64.decode(prefs.getString(name, null) ?: return null, Base64.NO_WRAP)
        repeat(TRIES) { attempt ->
            if (attempt > 0) SystemClock.sleep(PAUSE_MS) // the Keystore can be briefly unavailable
            try {
                // Never makes a new wrapping key here: that would lock the saved key out for good.
                val wrapping = wrappingKey()
                if (wrapping == null) {
                    trouble = "its Keystore key is gone"
                } else {
                    val cipher = Cipher.getInstance(TRANSFORM)
                    cipher.init(Cipher.DECRYPT_MODE, wrapping, GCMParameterSpec(128, sealed, 0, IV_BYTES))
                    val key = String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES))
                    trouble = null
                    return key
                }
            } catch (e: GeneralSecurityException) {
                trouble = e.javaClass.simpleName
            } catch (e: ProviderException) {
                trouble = e.javaClass.simpleName
            }
        }
        Log.w("Fastlearn", "saved key can't be opened: $trouble")
        return null
    }

    fun clear() = prefs.edit().remove(name).apply()

    private fun wrappingKey(): SecretKey? =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(name, null) as SecretKey?

    private fun newWrappingKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TRIES = 3
        const val PAUSE_MS = 100L
    }
}

/**
 * How long one question took, in milliseconds. The time spent drawing the box is left out.
 * [capture]: tap to frozen picture, 0 for a spoken question. [prepare] and [firstWord]: from lifting
 * the finger, or from the end of the spoken question, to the request sent and to the first word.
 */
data class Timing(val at: Long, val network: String, val capture: Long, val prepare: Long, val firstWord: Long, val kilobytes: Int) {
    val waited get() = capture + firstWord
}

class Store(context: Context) {
    val prefs: SharedPreferences = context.getSharedPreferences("fastlearn", Context.MODE_PRIVATE)
    val key = KeyBox(prefs)

    /** The private link to the notes website, if one is connected. */
    val site = KeyBox(prefs, "site_link")

    /** The website that the subjects' links belong to, also after disconnecting. */
    var siteHost: String?
        get() = prefs.getString("site_host", null)
        set(host) = prefs.edit().putString("site_host", host).apply()
    val subjects = Subjects(File(context.filesDir, "subjects"))

    /** The subject that questions are about; null for none. */
    var subject: String?
        get() = prefs.getString("subject", null)
        set(id) = prefs.edit().putString("subject", id).apply()

    var bubbleOn: Boolean
        get() = prefs.getBoolean(BUBBLE_ON, true)
        set(on) = prefs.edit().putBoolean(BUBBLE_ON, on).apply()

    /** Answers that are read aloud open as a thin strip, as the user last left them. */
    var answersMinimized: Boolean
        get() = prefs.getBoolean("answers_minimized", false)
        set(small) = prefs.edit().putBoolean("answers_minimized", small).apply()

    /** The bubble rests on one side, at a height given as a fraction, so it survives rotation. */
    var bubbleOnRight: Boolean
        get() = prefs.getBoolean("bubble_right", true)
        set(right) = prefs.edit().putBoolean("bubble_right", right).apply()
    var bubbleHeight: Float
        get() = prefs.getFloat("bubble_height", 0.4f)
        set(fraction) = prefs.edit().putFloat("bubble_height", fraction).apply()

    /** Newest first. Numbers only: nothing about what was on the screen. */
    fun timings(): List<Timing> = try {
        val all = JSONArray(prefs.getString(TIMINGS, "[]"))
        List(all.length()) {
            val o = all.getJSONObject(it)
            Timing(o.getLong("at"), o.getString("net"), o.getLong("cap"), o.getLong("prep"), o.getLong("first"), o.getInt("kb"))
        }
    } catch (e: JSONException) {
        emptyList()
    }

    fun addTiming(t: Timing) {
        val all = JSONArray()
        (listOf(t) + timings()).take(30).forEach {
            all.put(
                JSONObject().put("at", it.at).put("net", it.network).put("cap", it.capture)
                    .put("prep", it.prepare).put("first", it.firstWord).put("kb", it.kilobytes),
            )
        }
        prefs.edit().putString(TIMINGS, all.toString()).apply()
    }

    companion object {
        const val BUBBLE_ON = "bubble_on"
        const val TIMINGS = "timings"
    }
}
