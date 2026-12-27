package io.github.wuttttta.fastlearn

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.Collections

/** After a session, has Claude work what was asked and answered into the subject's learning notes. */
class Notetaker(private val subjects: Subjects, private val store: Store, private val claude: Claude) {

    private val main = Handler(Looper.getMainLooper())

    /** Exchanges that can't be worked in now, for example without internet, wait for the next time. */
    fun update(id: String, done: (Problem?) -> Unit = {}) {
        val subject = subjects.get(id)
        val waiting = subjects.waiting(id)
        val key = store.key.load()
        if (subject == null || waiting.isEmpty() || key == null || !busy.add(id)) return done(null)

        fun finish(problem: Problem?) {
            main.post {
                busy.remove(id)
                Log.i("Fastlearn", "notes: ${problem?.text ?: "updated"}")
                AppState.subjectsChanged()
                done(problem)
            }
        }
        val written = StringBuilder()
        claude.ask(key, Claude.notesBody(subject, waiting), object : Claude.Listener {
            override fun onText(piece: String) {
                written.append(piece)
            }

            override fun onDone(note: String?) {
                if (note != null || written.isBlank()) return finish(Problem(note ?: "Claude sent nothing."))
                subjects.saveNotes(id, written.toString())
                subjects.forget(id, waiting.size)
                finish(null)
            }

            override fun onProblem(problem: Problem) = finish(problem)
        })
    }

    private companion object {
        /** Shared, as the service and the app's screen each have a note taker. */
        val busy: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    }
}
