package io.github.wuttttta.fastlearn

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File

data class Material(val id: String, val name: String, val length: Int)

/** Something the user is learning. [about] is what they wrote themselves, [notes] what Claude keeps. */
data class Subject(val id: String, val name: String, val about: String, val materials: List<Material>, val notes: String) {
    val used get() = materials.sumOf { it.length }
    val room get() = (Subjects.ROOM - used).coerceAtLeast(0)
}

/** What Claude is told about a subject with every question. */
class Learning(val id: String, val name: String, val about: String, val material: String, val notes: String)

/**
 * The subjects, kept as plain files in the app's private folder. Each has its description, the text of
 * its material, the learning notes with one earlier version, and exchanges not yet worked into them.
 */
class Subjects(private val root: File) {

    fun all(): List<Subject> =
        root.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.mapNotNull { get(it.name) }

    fun get(id: String): Subject? {
        val o = read(id) ?: return null
        val list = o.getJSONArray("materials")
        val materials = List(list.length()) {
            val m = list.getJSONObject(it)
            Material(m.getString("id"), m.getString("name"), m.getInt("length"))
        }
        return Subject(id, o.getString("name"), o.getString("about"), materials, textOf(File(dir(id), NOTES)))
    }

    fun create(name: String): String = synchronized(lock) {
        var id = System.currentTimeMillis().toString()
        while (dir(id).exists()) id += "0"
        dir(id).mkdirs()
        write(id, JSONObject().put("name", name).put("about", "").put("materials", JSONArray()))
        id
    }

    fun describe(id: String, about: String) = change(id) { it.put("about", about) }

    fun rename(id: String, name: String) = change(id) { it.put("name", name) }

    fun delete(id: String) = synchronized(lock) { dir(id).deleteRecursively() }

    fun addMaterial(id: String, name: String, text: String) = change(id) {
        var file = 1
        while (materialFile(id, "$file").exists()) file++
        save(materialFile(id, "$file"), text)
        it.getJSONArray("materials").put(JSONObject().put("id", "$file").put("name", name).put("length", text.length))
    }

    fun removeMaterial(id: String, material: String) = change(id) {
        val list = it.getJSONArray("materials")
        for (i in list.length() - 1 downTo 0) if (list.getJSONObject(i).getString("id") == material) list.remove(i)
        materialFile(id, material).delete()
    }

    /** Keeps the version before, so a bad change can be undone. */
    fun saveNotes(id: String, notes: String) = synchronized(lock) {
        if (!dir(id).exists()) return@synchronized
        val now = File(dir(id), NOTES)
        save(File(dir(id), OLD_NOTES), textOf(now))
        save(now, notes.trim().take(LONGEST_NOTES))
    }

    fun hasEarlierNotes(id: String) = File(dir(id), OLD_NOTES).exists()

    fun undoNotes(id: String) = saveNotes(id, textOf(File(dir(id), OLD_NOTES)))

    fun learning(id: String): Learning? {
        val subject = get(id) ?: return null
        val material = subject.materials.joinToString("\n\n") {
            "<material title=\"${it.name.replace('"', '\'')}\">\n${textOf(materialFile(id, it.id))}\n</material>"
        }
        return Learning(id, subject.name, subject.about.trim(), material, subject.notes)
    }

    // ---- exchanges waiting to be worked into the notes ----

    fun remember(id: String, question: String, answer: String) = synchronized(lock) {
        if (!dir(id).exists() || answer.isBlank()) return@synchronized
        val line = JSONObject().put("q", question.take(LONGEST_LINE)).put("a", answer.take(LONGEST_LINE)).toString()
        save(File(dir(id), WAITING), (lines(id) + line).takeLast(MOST_WAITING).joinToString("\n"))
    }

    /** Question and answer pairs, oldest first. */
    fun waiting(id: String): List<Pair<String, String>> = lines(id).mapNotNull {
        try {
            JSONObject(it).run { getString("q") to getString("a") }
        } catch (e: JSONException) {
            null
        }
    }

    /** Drops the first [count]: they are in the notes now. */
    fun forget(id: String, count: Int) = synchronized(lock) {
        if (dir(id).exists()) save(File(dir(id), WAITING), lines(id).drop(count).joinToString("\n"))
    }

    // ---- files ----

    private fun lines(id: String) = textOf(File(dir(id), WAITING)).lines().filter { it.isNotBlank() }
    private fun dir(id: String) = File(root, id)
    private fun materialFile(id: String, material: String) = File(dir(id), "material-$material.txt")
    private fun textOf(file: File) = if (file.exists()) file.readText() else ""

    private fun read(id: String): JSONObject? {
        val file = File(dir(id), INFO)
        if (!file.exists()) return null
        return try {
            JSONObject(file.readText())
        } catch (e: JSONException) {
            null
        }
    }

    private fun write(id: String, info: JSONObject) = save(File(dir(id), INFO), info.toString())

    private fun change(id: String, how: (JSONObject) -> Unit) {
        synchronized(lock) {
            val info = read(id) ?: return
            how(info)
            write(id, info)
        }
    }

    /** Whole or not at all, even if the phone dies in the middle. */
    private fun save(file: File, text: String) {
        val fresh = File(file.path + ".new")
        fresh.writeText(text)
        check(fresh.renameTo(file)) { "can't replace ${file.name}" }
    }

    companion object {
        /**
         * Characters of material one subject can hold: roughly 80 full pages. It goes along with every
         * question, so more would make answers slower, and Haiku costs five times more above 100,000 tokens.
         */
        const val ROOM = 240_000
        private const val LONGEST_NOTES = 12_000
        private const val LONGEST_LINE = 1_500
        private const val MOST_WAITING = 80
        private const val INFO = "subject.json"
        private const val NOTES = "notes.md"
        private const val OLD_NOTES = "notes.old.md"
        private const val WAITING = "waiting.jsonl"
        private val lock = Any()
    }
}
