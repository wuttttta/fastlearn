package io.github.wuttttta.fastlearn

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Material(val id: String, val name: String, val length: Int)

/**
 * Something the user is learning. [about] is what they wrote about themselves, [mine] their own notes page,
 * [notes] the learning notes that Claude keeps. [apart]: was deleted on the website and is only on the phone.
 */
data class Subject(
    val id: String, val name: String, val about: String, val materials: List<Material>, val notes: String,
    val mine: String = "", val apart: Boolean = false,
) {
    val used get() = materials.sumOf { it.length }
    val room get() = (Subjects.ROOM - used).coerceAtLeast(0)
}

/** What Claude is told about a subject with every question. */
class Learning(val id: String, val name: String, val about: String, val material: String, val notes: String, val mine: String = "")

/** The three pages every subject has, on the phone and on the website. */
enum class Page(val kind: String) { MINE("notes"), LEARNING("learning"), ABOUT("about") }

/** Where a subject is on the website, and the last state of it that the phone has seen. */
class Link(val remote: String, val rev: Int)

/** A page with its text as last seen on the website ([site]) and as it is on the phone ([text]). */
class PageState(val id: String, val rev: Int, val site: String, val text: String)

class NewMaterial(val id: String, val name: String, val text: String, val key: String)

/**
 * The subjects, kept as plain files in the app's private folder. Each has its description, the text of
 * its material, the user's notes page, the learning notes with one earlier version, and exchanges not yet
 * worked into them. If the notes website is connected, also what the phone last saw there.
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
        return Subject(
            id, o.getString("name"), o.getString("about"), materials, textOf(File(dir(id), NOTES)),
            textOf(File(dir(id), MINE)), o.optBoolean("apart"),
        )
    }

    fun create(name: String): String = synchronized(lock) {
        var id = System.currentTimeMillis().toString()
        while (dir(id).exists()) id += "0"
        dir(id).mkdirs()
        write(id, JSONObject().put("name", name).put("about", "").put("materials", JSONArray()))
        id
    }

    fun describe(id: String, about: String) = change(id) { it.put("about", about) }

    fun rename(id: String, name: String) = change(id) { it.put("name", name).put("renamed", true) }

    fun delete(id: String) = synchronized(lock) {
        link(id)?.let { save(File(root, DELETED), (deleted() + it.remote).joinToString("\n")) }
        dir(id).deleteRecursively()
    }

    fun addMaterial(id: String, name: String, text: String) = change(id) {
        val file = freeFile(id)
        save(materialFile(id, file), text)
        it.getJSONArray("materials").put(JSONObject().put("id", file).put("name", name).put("length", text.length).put("key", newKey()))
    }

    fun removeMaterial(id: String, material: String) = change(id) {
        val list = it.getJSONArray("materials")
        for (i in list.length() - 1 downTo 0) {
            val one = list.getJSONObject(i)
            if (one.getString("id") != material) continue
            if (one.has("page")) it.put("removed", (it.optJSONArray("removed") ?: JSONArray()).put(one.getString("page")))
            list.remove(i)
        }
        materialFile(id, material).delete()
    }

    // ---- the user's notes page ----

    /** Saves what the user typed, starting from [seen]. The page may have changed in the meantime. */
    fun saveMine(id: String, seen: String, text: String) = change(id) {
        val file = File(dir(id), MINE)
        save(file, merge(seen, text, textOf(file)))
    }

    /** Does what Claude was asked to write. Returns how much of it could not be done. */
    fun write(id: String, writes: List<Write>): Int {
        var failed = 0
        change(id) {
            val file = File(dir(id), MINE)
            var text = textOf(file)
            for (write in writes) carryOut(write, text)?.let { text = it } ?: failed++
            save(file, text)
        }
        return failed
    }

    /** Keeps the version before, so a bad change can be undone. */
    fun saveNotes(id: String, notes: String) = synchronized(lock) {
        if (!dir(id).exists()) return@synchronized
        val now = File(dir(id), NOTES)
        save(File(dir(id), OLD_NOTES), textOf(now))
        save(now, notes.trim())
    }

    fun hasEarlierNotes(id: String) = File(dir(id), OLD_NOTES).exists()

    fun undoNotes(id: String) = saveNotes(id, textOf(File(dir(id), OLD_NOTES)))

    fun learning(id: String): Learning? {
        val subject = get(id) ?: return null
        val material = subject.materials.joinToString("\n\n") {
            "<material title=\"${it.name.replace('"', '\'')}\">\n${textOf(materialFile(id, it.id))}\n</material>"
        }
        return Learning(id, subject.name, subject.about.trim(), material, subject.notes, subject.mine)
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

    // ---- the website ----

    fun link(id: String): Link? = read(id)?.takeIf { it.has("remote") }?.let { Link(it.getString("remote"), it.getInt("rev")) }

    /** The subject is [remote] on the website from now on. Nothing there has been seen yet. */
    fun join(id: String, remote: String) = change(id) { it.put("remote", remote).put("rev", 0) }

    fun unlink(id: String, apart: Boolean) = change(id) {
        listOf("remote", "rev", "pages", "removed", "renamed", "key").forEach(it::remove)
        it.getJSONArray("materials").objects().forEach { m -> m.remove("page"); m.remove("rev"); m.put("key", newKey()) }
        Page.entries.forEach { page -> siteCopy(id, page).delete() }
        it.put("apart", apart)
    }

    /** For a website other than the one before: whatever was known about that one is no longer true. */
    fun forgetSite() = synchronized(lock) {
        all().forEach { unlink(it.id, apart = false) }
        File(root, DELETED).delete()
    }

    /** The same for every attempt, so that a subject isn't created twice. */
    fun creationKey(id: String): String {
        change(id) { if (!it.has("key")) it.put("key", newKey()) }
        return read(id)?.optString("key").orEmpty()
    }

    /** Subjects deleted on the phone that may still be on the website. */
    fun deleted(): List<String> = textOf(File(root, DELETED)).lines().filter { it.isNotBlank() }
    fun deletionSent(remote: String) = synchronized(lock) { save(File(root, DELETED), (deleted() - remote).joinToString("\n")) }

    fun newName(id: String): String? = read(id)?.takeIf { it.optBoolean("renamed") }?.getString("name")
    fun nameSent(id: String, name: String) = change(id) { if (it.getString("name") == name) it.remove("renamed") }

    fun removedPages(id: String): List<String> = read(id)?.optJSONArray("removed")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
    fun removalSent(id: String, page: String) = change(id) { it.put("removed", JSONArray(removedPages(id) - page)) }

    fun newMaterials(id: String): List<NewMaterial> {
        // Material from before the website was connected has no key yet.
        change(id) { it.getJSONArray("materials").objects().forEach { m -> if (!m.has("key")) m.put("key", newKey()) } }
        return read(id)?.getJSONArray("materials")?.objects().orEmpty().filter { !it.has("page") }.map {
            NewMaterial(it.getString("id"), it.getString("name"), textOf(materialFile(id, it.getString("id"))), it.getString("key"))
        }
    }

    fun materialSent(id: String, material: String, page: String, rev: Int) = change(id) {
        val sent = it.getJSONArray("materials").objects().firstOrNull { m -> m.getString("id") == material }
        // Removed on the phone while it was being sent: then it has to go there too.
        if (sent != null) sent.put("page", page).put("rev", rev) else it.put("removed", (it.optJSONArray("removed") ?: JSONArray()).put(page))
    }

    /** Null when the website hasn't told about this page yet. */
    fun state(id: String, page: Page): PageState? {
        synchronized(lock) {
            val info = read(id) ?: return null
            val known = info.optJSONObject("pages")?.optJSONObject(page.kind) ?: return null
            return PageState(known.getString("id"), known.getInt("rev"), textOf(siteCopy(id, page)), textOf(id, info, page))
        }
    }

    /** The website has saved [text] as version [rev]. */
    fun sent(id: String, page: Page, text: String, rev: Int) = change(id) {
        val known = it.optJSONObject("pages")?.optJSONObject(page.kind)
        if (known != null && known.getInt("rev") < rev) {
            known.put("rev", rev)
            save(siteCopy(id, page), text)
        }
    }

    fun receivePage(id: String, page: Page, got: SitePage) = change(id) { receive(id, it, page, got) }

    /** Takes over a new state of the website, keeping what was changed on the phone since. */
    fun receive(id: String, got: SiteSubject) = change(id) { info ->
        if (info.optString("remote") != got.id) return@change
        if (!info.optBoolean("renamed")) info.put("name", got.name)
        for (page in Page.entries) got.pages.firstOrNull { it.kind == page.kind }?.let { receive(id, info, page, it) }

        val list = info.getJSONArray("materials")
        val removed = removedPages(id)
        for (page in got.pages.filter { it.kind == MATERIAL }) {
            val text = page.text ?: continue
            if (page.id in removed) continue
            val known = list.objects().firstOrNull { it.optString("page") == page.id || (!it.has("page") && textOf(materialFile(id, it.getString("id"))) == text && it.getString("name") == page.title) }
            if (known != null && known.has("page") && known.getInt("rev") >= page.rev) continue
            val one = known ?: JSONObject().put("id", freeFile(id)).put("key", newKey()).also { list.put(it) }
            save(materialFile(id, one.getString("id")), text)
            one.put("page", page.id).put("rev", page.rev).put("name", page.title).put("length", text.length)
        }
        for (i in list.length() - 1 downTo 0) {
            val one = list.getJSONObject(i)
            // One newer than this answer isn't missing: it was only just sent.
            if (!one.has("page") || one.getInt("rev") > got.rev || got.pages.any { it.id == one.getString("page") }) continue
            materialFile(id, one.getString("id")).delete()
            list.remove(i)
        }
        info.put("rev", maxOf(info.optInt("rev"), got.rev))
    }

    private fun receive(id: String, info: JSONObject, page: Page, got: SitePage) {
        val pages = info.optJSONObject("pages") ?: JSONObject().also { info.put("pages", it) }
        val known = pages.optJSONObject(page.kind)
        val text = got.text ?: return
        if (known != null && known.getInt("rev") >= got.rev) return
        val here = textOf(id, info, page)
        val merged = merge(textOf(siteCopy(id, page)), here, text)
        if (merged != here) {
            when (page) {
                Page.ABOUT -> info.put("about", merged)
                Page.MINE -> save(File(dir(id), MINE), merged)
                Page.LEARNING -> {
                    save(File(dir(id), OLD_NOTES), here)
                    save(File(dir(id), NOTES), merged)
                }
            }
        }
        save(siteCopy(id, page), text)
        pages.put(page.kind, JSONObject().put("id", got.id).put("rev", got.rev))
    }

    private fun textOf(id: String, info: JSONObject, page: Page) = when (page) {
        Page.MINE -> textOf(File(dir(id), MINE))
        Page.LEARNING -> textOf(File(dir(id), NOTES))
        Page.ABOUT -> info.getString("about")
    }

    // ---- files ----

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
    private fun newKey() = UUID.randomUUID().toString()
    private fun siteCopy(id: String, page: Page) = File(dir(id), "site-${page.kind}.md")
    private fun freeFile(id: String): String = generateSequence(1) { it + 1 }.map { "$it" }.first { !materialFile(id, it).exists() }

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
        private const val LONGEST_LINE = 1_500
        private const val MOST_WAITING = 80
        private const val INFO = "subject.json"
        private const val NOTES = "notes.md"
        private const val OLD_NOTES = "notes.old.md"
        private const val MINE = "my-notes.md"
        private const val WAITING = "waiting.jsonl"
        private const val DELETED = "deleted.txt"
        private const val MATERIAL = "material"
        private val lock = Any()
    }
}
