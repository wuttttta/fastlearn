package io.github.wuttttta.fastlearn

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.TimeUnit

/** [text] is null when it hasn't changed since the version that was asked about. */
class SitePage(val id: String, val kind: String, val title: String, val rev: Int, val text: String?)

class SiteSubject(val id: String, val name: String, val rev: Int, val pages: List<SitePage> = emptyList())

class SiteTrouble(val why: Why, message: String) : IOException(message) {
    enum class Why { OFFLINE, REFUSED, GONE, TOO_BIG, OTHER }
}

/** The notes website. Every call can throw a [SiteTrouble] and takes time. */
interface Site {
    /** Fails with OFFLINE, not with GONE, when the website has its notes turned off. */
    fun subjects(): List<SiteSubject>
    fun create(name: String, key: String): SiteSubject
    fun rename(id: String, name: String)
    fun delete(id: String)
    /** Null when nothing is newer than [since], after waiting up to [wait] seconds for it. */
    fun subject(id: String, since: Int, wait: Int): SiteSubject?
    /** The new version number, or the page as it is now when [base] is no longer the latest. */
    fun write(id: String, page: String, base: Int, text: String): Written
    fun append(id: String, page: String, text: String, key: String)
    fun addPage(id: String, title: String, text: String, key: String): SitePage
    fun removePage(id: String, page: String)
}

sealed interface Written {
    class Saved(val rev: Int) : Written
    class Newer(val page: SitePage) : Written
}

/** The private link that connects the phone. The part after # is the token; it opens the notes and nothing else. */
class SiteLink(val base: String, val host: String, val token: String) {
    companion object {
        /** Throws IllegalArgumentException with a message for the user. */
        fun parse(link: String, allowHttp: Boolean = BuildConfig.DEBUG): SiteLink {
            val uri = try {
                URI(link.trim())
            } catch (e: URISyntaxException) {
                throw IllegalArgumentException(NOT_A_LINK)
            }
            val safe = uri.scheme == "https" || (allowHttp && uri.scheme == "http")
            val parts = uri.rawFragment.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val token = parts["t"].orEmpty()
            require(safe && uri.host != null && Regex("[0-9A-Za-z_-]{20,200}").matches(token)) { NOT_A_LINK }
            // The website's everyday link also opens everything else there. That doesn't belong on the phone.
            require(parts["learn"] == "1") { "This link opens the whole website, not only your notes. Use the link made for Fastlearn; it ends with learn=1." }
            val port = if (uri.port > 0) ":${uri.port}" else ""
            return SiteLink("${uri.scheme}://${uri.host}$port", uri.host, token)
        }

        private const val NOT_A_LINK = "That doesn't look like the link for Fastlearn. Copy all of it, from https to the end."
    }
}

class HttpSite(private val link: SiteLink) : Site, AutoCloseable {

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS) // longer than the website holds a question open
        .followRedirects(false)
        .build()

    /** Ends calls that are still waiting. */
    override fun close() = http.dispatcher.cancelAll()

    override fun subjects(): List<SiteSubject> {
        val got = try {
            call("GET", "")
        } catch (e: SiteTrouble) {
            if (e.why != SiteTrouble.Why.GONE) throw e
            throw SiteTrouble(SiteTrouble.Why.OFFLINE, "The Learn pages are turned off on ${link.host}. Until they are turned on there, everything stays on this phone.")
        }
        return got.getJSONArray("subjects").objects().map { subjectOf(it) }
    }

    override fun create(name: String, key: String) = subjectOf(call("POST", "", JSONObject().put("name", name).put("key", key)))

    override fun rename(id: String, name: String) {
        call("PUT", "/$id", JSONObject().put("name", name))
    }

    override fun delete(id: String) {
        call("DELETE", "/$id")
    }

    override fun subject(id: String, since: Int, wait: Int): SiteSubject? {
        val got = call("GET", "/$id?since=$since&wait=$wait")
        return if (got.optBoolean("unchanged")) null else subjectOf(got)
    }

    override fun write(id: String, page: String, base: Int, text: String): Written {
        val got = call("PUT", "/$id/pages/$page", JSONObject().put("base", base).put("text", text))
        return got.optJSONObject("page")?.let { Written.Newer(pageOf(it)) } ?: Written.Saved(got.getInt("rev"))
    }

    override fun append(id: String, page: String, text: String, key: String) {
        call("POST", "/$id/pages/$page/append", JSONObject().put("text", text).put("key", key))
    }

    override fun addPage(id: String, title: String, text: String, key: String) =
        pageOf(call("POST", "/$id/pages", JSONObject().put("title", title).put("text", text).put("key", key)))

    override fun removePage(id: String, page: String) {
        call("DELETE", "/$id/pages/$page")
    }

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        val request = Request.Builder().url("${link.base}/api/learn/subjects$path")
            .header("Authorization", "Bearer ${link.token}")
            .method(method, body?.toString()?.toRequestBody(JSON))
            .build()
        val (status, text) = try {
            http.newCall(request).execute().use { it.code to it.body!!.string() }
        } catch (e: IOException) {
            throw SiteTrouble(SiteTrouble.Why.OFFLINE, "${link.host} can't be reached right now. Changes are sent as soon as it can.")
        }
        when {
            status in 200..299 || status == 409 -> Unit
            status == 401 || status == 403 -> throw SiteTrouble(SiteTrouble.Why.REFUSED, "${link.host} no longer accepts this link. Connect again with a new one.")
            status == 404 -> throw SiteTrouble(SiteTrouble.Why.GONE, "This is no longer on ${link.host}.")
            status == 413 -> throw SiteTrouble(SiteTrouble.Why.TOO_BIG, "This is too long for ${link.host}, so it stays on the phone only.")
            // Behind the tunnel, these say that the website itself is down.
            status in 502..504 || status in 520..530 -> throw SiteTrouble(SiteTrouble.Why.OFFLINE, "${link.host} is not running right now. Changes are sent as soon as it is.")
            else -> throw SiteTrouble(SiteTrouble.Why.OTHER, "${link.host} answered with an error ($status).")
        }
        return try {
            if (text.isBlank()) JSONObject() else JSONObject(text)
        } catch (e: JSONException) {
            throw SiteTrouble(SiteTrouble.Why.OTHER, "${link.host} sent something this app can't read.")
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()

        fun JSONArray.objects() = List(length()) { getJSONObject(it) }

        fun subjectOf(o: JSONObject) =
            SiteSubject(o.getString("id"), o.getString("name"), o.getInt("rev"), o.optJSONArray("pages")?.objects().orEmpty().map { pageOf(it) })

        fun pageOf(o: JSONObject) = SitePage(
            o.getString("id"), o.getString("kind"), o.optString("title"), o.getInt("rev"),
            if (o.has("text")) o.getString("text") else null,
        )
    }
}
