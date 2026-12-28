package io.github.wuttttta.fastlearn

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The connection to the notes website, shared by the service and the app's screen. Optional: without it
 * everything here does nothing, and the subjects stay on the phone. Never call the network from the caller's thread.
 */
class Website private constructor(private val store: Store) {

    /** The website's name while one is connected. */
    var host by mutableStateOf<String?>(null)
        private set
    /** What is wrong with the connection, in words; null while it works. */
    var trouble by mutableStateOf<String?>(null)
        private set
    var connecting by mutableStateOf(false)
        private set

    private val subjects = store.subjects
    private val worker = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "website").apply { isDaemon = true } }
    private val planned = HashMap<String, ScheduledFuture<*>>()
    private val followers = HashMap<String, Follower>()

    init {
        worker.execute { host = link()?.host }
    }

    private fun link(): SiteLink? = store.site.load()?.let {
        try {
            SiteLink.parse(it)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Calls back, maybe on another thread, with a message when it did not work and whether the link itself is to blame. */
    fun connect(text: String, done: (message: String?, badLink: Boolean) -> Unit) {
        val link = try {
            SiteLink.parse(text)
        } catch (e: IllegalArgumentException) {
            return done(e.message, true)
        }
        connecting = true
        worker.execute {
            var message: String? = null
            var refused = false
            try {
                val site = HttpSite(link)
                site.subjects() // shows whether the link works, before anything is changed
                if (store.siteHost != link.base) subjects.forgetSite()
                store.siteHost = link.base
                store.site.save(text.trim())
                host = link.host
                Sync(subjects, site).everything()
                trouble = null
            } catch (e: SiteTrouble) {
                refused = e.why == SiteTrouble.Why.REFUSED
                message = if (refused) "${link.host} doesn't accept this link. Copy it again, in full, or make a new one." else e.message
                Log.w(TAG, "website: ${e.why}")
            }
            connecting = false
            AppState.subjectsChanged()
            done(message, refused)
        }
    }

    /** The subjects stay on both sides; changes no longer reach the other. */
    fun disconnect() {
        store.site.clear()
        host = null
        trouble = null
        synchronized(followers) { followers.values.forEach { it.end() } }
    }

    /** Looks for new, changed and deleted subjects. */
    fun refresh() = attempt { it.everything() }

    /** Something changed on the phone. Sent at once if [now], else when the typing pauses. */
    fun changed(id: String, now: Boolean = false) = plan(id, if (now) 0 else TYPING_PAUSE_MS, RETRIES)

    /** Brings one subject up to date if it can, then goes on in any case. */
    fun inStep(id: String, then: () -> Unit) = attempt(then) { it.exchange(id) }

    private fun plan(id: String, wait: Long, tries: Int) {
        synchronized(planned) {
            planned.remove(id)?.cancel(false)
            planned[id] = worker.schedule(Runnable {
                val why = attemptNow { it.exchange(id) }
                if (why == SiteTrouble.Why.OFFLINE && tries > 0) plan(id, RETRY_MS, tries - 1)
            }, wait, TimeUnit.MILLISECONDS)
        }
    }

    private fun attempt(then: () -> Unit = {}, action: (Sync) -> Unit) {
        worker.execute {
            attemptNow(action)
            then()
        }
    }

    /** What went wrong; null when it worked, or when no website is connected. */
    private fun attemptNow(action: (Sync) -> Unit): SiteTrouble.Why? {
        val link = link() ?: return null
        val why = try {
            action(Sync(subjects, HttpSite(link)))
            trouble = null
            null
        } catch (e: SiteTrouble) {
            report(e)
        }
        AppState.subjectsChanged()
        return why
    }

    private fun report(e: SiteTrouble): SiteTrouble.Why {
        Log.w(TAG, "website: ${e.why}")
        // The page itself says so when a subject was deleted there.
        trouble = if (e.why == SiteTrouble.Why.GONE) null else e.message
        return e.why
    }

    // ---- live ----

    /** Takes over every change on the website within about a second, until closed. */
    fun follow(id: String): AutoCloseable {
        synchronized(followers) { followers.getOrPut(id) { Follower(id) }.users++ }
        var open = true
        return AutoCloseable {
            synchronized(followers) {
                val follower = followers[id]
                if (open && follower != null && --follower.users == 0) {
                    follower.end()
                    followers.remove(id)
                }
                open = false
            }
        }
    }

    private inner class Follower(private val id: String) {
        var users = 0
        @Volatile private var over = false
        @Volatile private var site: HttpSite? = null

        init {
            thread(name = "website-live", isDaemon = true) { watch() }
        }

        fun end() {
            over = true
            thread { site?.close() } // closing a connection counts as using the network
        }

        private fun watch() {
            val site = HttpSite(link() ?: return).also { site = it }
            val sync = Sync(subjects, site)
            var pause = SHORTEST_PAUSE_MS
            var fresh = true
            while (!over) {
                try {
                    if (fresh) sync.exchange(id)
                    if (subjects.link(id) == null) return
                    val news = sync.pull(id, WAIT_S)
                    if (fresh || news) AppState.subjectsChanged()
                    if (news) Log.i(TAG, "website: changes taken over")
                    fresh = false
                    trouble = null
                    pause = SHORTEST_PAUSE_MS
                } catch (e: SiteTrouble) {
                    if (over) return
                    val why = report(e)
                    AppState.subjectsChanged()
                    if (why == SiteTrouble.Why.REFUSED || why == SiteTrouble.Why.GONE) return
                    fresh = true
                    pause = (pause * 2).coerceAtMost(LONGEST_PAUSE_MS)
                }
                Thread.sleep(pause)
            }
        }
    }

    companion object {
        private const val TAG = "Fastlearn"
        private const val TYPING_PAUSE_MS = 800L
        private const val RETRY_MS = 30_000L
        private const val RETRIES = 20
        private const val WAIT_S = 20
        private const val SHORTEST_PAUSE_MS = 500L
        private const val LONGEST_PAUSE_MS = 30_000L

        private var only: Website? = null

        @Synchronized
        fun of(context: Context): Website = only ?: Website(Store(context.applicationContext)).also { only = it }
    }
}
