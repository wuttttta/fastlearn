package io.github.wuttttta.fastlearn

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Live state shared between the service and the app's screen; both run in the same process. */
object AppState {
    var serviceConnected by mutableStateOf(false)

    /** Ends the hands-free session, if there is one. Set by the service. */
    var endSession: (() -> Unit)? = null
}

/** The API key, encrypted with a key that never leaves the Android Keystore. */
class KeyBox(private val prefs: SharedPreferences) {

    fun has() = prefs.contains(PREF)

    fun save(apiKey: String) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        val sealed = cipher.iv + cipher.doFinal(apiKey.toByteArray())
        prefs.edit().putString(PREF, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    /** Null when there is none, or when the Keystore can no longer open it. */
    fun load(): String? {
        val sealed = Base64.decode(prefs.getString(PREF, null) ?: return null, Base64.NO_WRAP)
        return try {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
            String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES))
        } catch (e: GeneralSecurityException) {
            null
        }
    }

    fun clear() = prefs.edit().remove(PREF).apply()

    private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    private companion object {
        const val PREF = "api_key"
        const val ALIAS = "api_key"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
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

    var bubbleOn: Boolean
        get() = prefs.getBoolean(BUBBLE_ON, true)
        set(on) = prefs.edit().putBoolean(BUBBLE_ON, on).apply()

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
