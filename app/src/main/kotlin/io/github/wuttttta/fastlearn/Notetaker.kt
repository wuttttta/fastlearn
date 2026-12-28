package io.github.wuttttta.fastlearn

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.Collections

/** After a session, has Claude work what was asked and answered into the subject's learning notes. */
class Notetaker(private val subjects: Subjects, private val store: Store, private val claude: Claude, private val website: Website) {

    private val main = Handler(Looper.getMainLooper())

    /** Exchanges that can't be worked in now, for example without internet, wait for the next time. */
    fun update(id: String, done: (Problem?) -> Unit = {}) {
        if (subjects.waiting(id).isEmpty() || !busy.add(id)) return done(null)
        // The notes may just have been corrected on the website.
        website.inStep(id) {
            main.post {
                write(id, TRIES) { problem ->
                    main.post {
                        busy.remove(id)
                        Log.i("Fastlearn", "notes: ${problem?.text ?: "updated"}")
                        AppState.subjectsChanged()
                        done(problem)
                    }
                }
            }
        }
    }

    private fun write(id: String, tries: Int, finish: (Problem?) -> Unit) {
        val subject = subjects.get(id) ?: return finish(null)
        val key = store.key.load() ?: return finish(Session.noKey(store))
        val waiting = subjects.waiting(id)
        val written = StringBuilder()
        claude.ask(key, Claude.notesBody(subject, waiting), object : Claude.Listener {
            override fun onText(piece: String) {
                written.append(piece)
            }

            override fun onDone(note: String?) {
                if (note != null || written.isBlank()) return finish(Problem(note ?: "Claude sent nothing."))
                website.inStep(id) {
                    // Edited while Claude was writing, here or on the website: once more, from the edited notes.
                    if (tries > 1 && subjects.get(id)?.notes != subject.notes) {
                        main.post { write(id, tries - 1, finish) }
                    } else {
                        subjects.saveNotes(id, written.toString().take(LONGEST))
                        subjects.forget(id, waiting.size)
                        website.changed(id, now = true)
                        finish(null)
                    }
                }
            }

            override fun onProblem(problem: Problem) = finish(problem)
        })
    }

    private companion object {
        const val TRIES = 3
        const val LONGEST = 12_000

        /** Shared, as the service and the app's screen each have a note taker. */
        val busy: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    }
}
