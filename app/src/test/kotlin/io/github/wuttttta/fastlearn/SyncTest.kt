package io.github.wuttttta.fastlearn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The website's rules, in memory. [losesAnswers]: does what it is asked, but the answer never arrives. */
private class FakeSite : Site {
    class P(val id: String, val kind: String, val title: String, var rev: Int, var text: String)
    class S(val id: String, var name: String, var rev: Int = 1, val pages: MutableList<P> = mutableListOf())

    val all = mutableListOf<S>()
    var losesAnswers = false
    var offline = false
    var turnedOff = false
    var before: () -> Unit = {}
    private val keys = HashMap<String, Any>()
    private var ids = 0

    private fun <T> call(action: () -> T): T {
        if (offline) throw SiteTrouble(SiteTrouble.Why.OFFLINE, "offline")
        if (turnedOff) gone()
        val result = action()
        if (losesAnswers) throw SiteTrouble(SiteTrouble.Why.OFFLINE, "lost")
        return result
    }
    private fun gone(): Nothing = throw SiteTrouble(SiteTrouble.Why.GONE, "gone")
    private fun find(id: String) = all.firstOrNull { it.id == id } ?: gone()
    private fun P.shown(since: Int = 0) = SitePage(id, kind, title, rev, text.takeIf { since == 0 || rev > since })
    private fun S.shown(since: Int = 0) = SiteSubject(id, name, rev, pages.map { it.shown(since) })

    fun page(name: String, kind: String) = all.first { it.name == name }.pages.first { it.kind == kind }
    fun text(name: String, kind: String) = page(name, kind).text
    fun type(name: String, kind: String, text: String) = all.first { it.name == name }.let { s -> page(name, kind).let { it.text = text; it.rev = ++s.rev } }
    fun make(name: String) = S("s${++ids}", name).also { s ->
        listOf("notes", "learning", "about").forEach { s.pages.add(P("p${++ids}", it, it, 1, "")) }
        all.add(s)
    }

    override fun subjects() = if (turnedOff) throw SiteTrouble(SiteTrouble.Why.OFFLINE, "off") else call { all.map { SiteSubject(it.id, it.name, it.rev) } }
    override fun create(name: String, key: String) = call { (keys.getOrPut(key) { make(name) } as S).shown() }
    override fun rename(id: String, name: String) = call { find(id).let { it.name = name; it.rev++; Unit } }
    override fun delete(id: String) = call { all.remove(find(id)); Unit }
    override fun subject(id: String, since: Int, wait: Int) = call { find(id).let { if (since > 0 && it.rev <= since) null else it.shown(since) } }
    override fun write(id: String, page: String, base: Int, text: String) = call {
        before().also { before = {} }
        val s = find(id)
        val p = s.pages.firstOrNull { it.id == page } ?: gone()
        if (p.rev != base) Written.Newer(p.shown()) else { p.text = text; p.rev = ++s.rev; Written.Saved(p.rev) }
    }
    override fun append(id: String, page: String, text: String, key: String) = call {
        keys.getOrPut(key) {
            val s = find(id)
            s.pages.first { it.id == page }.let { it.text += "\n\n$text"; it.rev = ++s.rev }
        }
        Unit
    }
    override fun addPage(id: String, title: String, text: String, key: String) = call {
        (keys.getOrPut(key) { find(id).let { s -> P("p${++ids}", "material", title, ++s.rev, text).also(s.pages::add) } } as P).shown()
    }
    override fun removePage(id: String, page: String) = call {
        val s = find(id)
        if (!s.pages.removeIf { it.id == page }) gone()
        s.rev++
        Unit
    }
}

class SyncTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val subjects by lazy { Subjects(folder.root) }
    private val site = FakeSite()
    private val sync by lazy { Sync(subjects, site) }

    private fun failing(action: () -> Unit) = try {
        action()
        throw AssertionError("should have failed")
    } catch (e: SiteTrouble) {
        e.why
    }

    @Test
    fun `both sides start with what the other has`() {
        val biology = subjects.create("Biology")
        subjects.describe(biology, "Exam in May")
        subjects.addMaterial(biology, "Week 1", "Osmosis")
        subjects.saveNotes(biology, "Knows cells")
        subjects.write(biology, listOf(Write.Add("Ask about ATP")))
        site.make("Greek")
        site.type("Greek", "notes", "alpha")
        site.make("biology ") // made there under the same name

        sync.everything()
        assertEquals(listOf("Greek", "biology "), site.all.map { it.name })
        assertEquals("Exam in May", site.text("biology ", "about"))
        assertEquals("Knows cells", site.text("biology ", "learning"))
        assertEquals("Ask about ATP", site.text("biology ", "notes"))
        assertEquals("Osmosis", site.text("biology ", "material"))
        val greek = subjects.all().first { it.name == "Greek" }
        assertEquals("alpha", greek.mine)

        val revs = site.all.map { it.rev }
        sync.everything()
        assertEquals("nothing left to send", revs, site.all.map { it.rev })
        assertEquals(1, subjects.get(biology)!!.materials.size)
    }

    @Test
    fun `edits on both sides are kept`() {
        val id = subjects.create("x")
        subjects.write(id, listOf(Write.Add("one\ntwo\nthree")))
        sync.exchange(id)
        site.type("x", "notes", "ONE\ntwo\nthree")
        subjects.write(id, listOf(Write.Change("three", "3"), Write.Add("four")))
        sync.exchange(id)
        assertEquals("ONE\ntwo\n3\n\nfour", site.text("x", "notes"))
        assertEquals("ONE\ntwo\n3\n\nfour", subjects.get(id)!!.mine)

        // Typed on the website at the very moment the phone sends its own change.
        subjects.write(id, listOf(Write.Change("two", "2")))
        site.before = { site.type("x", "notes", site.text("x", "notes") + "\n\nfive") }
        sync.exchange(id)
        assertEquals("ONE\n2\n3\n\nfour\n\nfive", site.text("x", "notes"))
        assertEquals(site.text("x", "notes"), subjects.get(id)!!.mine)

        site.type("x", "about", "new")
        assertTrue(sync.pull(id, 0))
        assertFalse(sync.pull(id, 0))
        assertEquals("new", subjects.get(id)!!.about)
        site.type("x", "learning", "corrected")
        sync.exchange(id)
        subjects.undoNotes(id)
        sync.exchange(id)
        assertEquals("undone there too", "", site.text("x", "learning"))
    }

    @Test
    fun `lost answers and bad connections do no harm`() {
        val id = subjects.create("x")
        subjects.addMaterial(id, "Week 1", "Osmosis")
        subjects.write(id, listOf(Write.Add("one")))
        fun roughly() {
            site.losesAnswers = true
            assertEquals(SiteTrouble.Why.OFFLINE, failing { sync.exchange(id) })
            site.losesAnswers = false
        }
        roughly()
        sync.exchange(id)
        assertEquals(1, site.all.size)
        assertEquals("one", site.text("x", "notes"))
        assertEquals(4, site.all[0].pages.size)

        subjects.write(id, listOf(Write.Add("two")))
        // The paragraph arrives, its answer doesn't, and another one is added in the meantime.
        val state = subjects.state(id, Page.MINE)!!
        site.append(site.all[0].id, state.id, "two", "k")
        subjects.write(id, listOf(Write.Add("three")))
        sync.exchange(id)
        assertEquals("one\n\ntwo\n\nthree", site.text("x", "notes"))
        assertEquals("one\n\ntwo\n\nthree", subjects.get(id)!!.mine)

        site.offline = true
        subjects.write(id, listOf(Write.Add("four")))
        assertEquals(SiteTrouble.Why.OFFLINE, failing { sync.exchange(id) })
        assertTrue(subjects.get(id)!!.mine.endsWith("four"))
        site.offline = false
        sync.exchange(id)
        assertTrue(site.text("x", "notes").endsWith("three\n\nfour"))
    }

    @Test
    fun `material comes and goes on both sides`() {
        val id = subjects.create("x")
        subjects.addMaterial(id, "A", "aaa")
        subjects.addMaterial(id, "B", "bbb")
        sync.exchange(id)
        subjects.removeMaterial(id, subjects.get(id)!!.materials.first().id)
        subjects.addMaterial(id, "A", "aaa") // the same again
        site.addPage(site.all[0].id, "C", "ccc", "k1")
        site.removePage(site.all[0].id, site.all[0].pages.first { it.title == "B" }.id)
        sync.exchange(id)
        assertEquals(setOf("A", "C"), site.all[0].pages.filter { it.kind == "material" }.map { it.title }.toSet())
        assertEquals(setOf("A", "C"), subjects.get(id)!!.materials.map { it.name }.toSet())
        assertTrue("ccc" in subjects.learning(id)!!.material && "bbb" !in subjects.learning(id)!!.material)

        // An answer from before the phone added something doesn't mean that it was deleted.
        val old = site.subject(site.all[0].id, 0, 0)!!
        subjects.addMaterial(id, "D", "ddd")
        sync.exchange(id)
        subjects.receive(id, old)
        assertEquals(3, subjects.get(id)!!.materials.size)
    }

    @Test
    fun `deleting and renaming`() {
        val a = subjects.create("a")
        val b = subjects.create("b")
        sync.everything()
        subjects.rename(a, "A")
        subjects.delete(b)
        sync.everything()
        assertEquals(listOf("A"), site.all.map { it.name })
        assertEquals(listOf("A"), subjects.all().map { it.name })
        assertEquals(emptyList<String>(), subjects.deleted())

        // Deleted on the website: the phone keeps its copy and leaves the website alone.
        subjects.write(a, listOf(Write.Add("mine")))
        site.all.clear()
        sync.everything()
        assertTrue(subjects.get(a)!!.apart)
        assertEquals("mine", subjects.get(a)!!.mine)
        sync.everything()
        assertEquals(0, site.all.size)
        subjects.unlink(a, apart = false)
        sync.exchange(a)
        assertEquals("mine", site.text("A", "notes"))

        site.all.clear()
        assertEquals(SiteTrouble.Why.GONE, failing { sync.pull(a, 0) })
        assertTrue(subjects.get(a)!!.apart)
        subjects.forgetSite()
        assertNull(subjects.link(a))
        assertFalse(subjects.get(a)!!.apart)
    }

    @Test
    fun `turning the website's notes off isn't deleting them`() {
        val id = subjects.create("x")
        sync.everything()
        site.turnedOff = true
        subjects.write(id, listOf(Write.Add("meanwhile")))
        assertEquals(SiteTrouble.Why.OFFLINE, failing { sync.pull(id, 0) })
        assertEquals(SiteTrouble.Why.OFFLINE, failing { sync.exchange(id) })
        assertEquals(SiteTrouble.Why.OFFLINE, failing { sync.everything() })
        assertFalse(subjects.get(id)!!.apart)
        site.turnedOff = false
        sync.everything()
        assertEquals("meanwhile", site.text("x", "notes"))
        assertEquals(1, subjects.all().size)
        assertEquals(1, site.all.size)
    }

    @Test
    fun `two versions of a text become one`() {
        assertEquals("b", merge("a", "a", "b"))
        assertEquals("b", merge("a", "b", "a"))
        assertEquals("a\n\ny\n\nx", merge("a", "a\n\nx", "a\n\ny"))
        assertEquals("both empty before", "y\n\nx", merge("", "x", "y"))
        assertEquals("has it already", "a\n\nx\n\ny", merge("a", "a\n\nx\n\ny", "a\n\nx"))
        assertEquals("a\nb\nd", merge("a\nb\nc", "a\nb\nc\nd", "a\nb"))
        assertEquals("1\nb\n3", merge("a\nb\nc", "1\nb\nc", "a\nb\n3"))
        assertEquals("the same line on both sides", "a\nwebsite\nphone\nc", merge("a\nb\nc", "a\nphone\nc", "a\nwebsite\nc"))
    }

    @Test
    fun `claude's writing is taken out of the answer`() {
        val answer = "Sure. <note>ATP < ADP\n- x</note>It's down.<change><old>one</old><new></new></change> 3 < 4 <notes>"
        for (step in 1..9) {
            val filter = WriteFilter()
            val shown = answer.chunked(step).joinToString("") { filter.add(it) } + filter.end()
            assertEquals("Sure. It's down. 3 < 4 <notes>", shown)
            assertEquals(listOf(Write.Add("ATP < ADP\n- x"), Write.Change("one", "")), filter.writes())
            assertEquals(emptyList<Write>(), filter.writes())
        }
        val broken = WriteFilter()
        assertEquals("Yes. ", broken.add("Yes. <note>half") + broken.end())
        assertEquals(emptyList<Write>(), broken.writes())
    }

    @Test
    fun `changes need the exact words once`() {
        assertEquals("a\n\nc", carryOut(Write.Change("b", ""), "a\n\nb\n\nc"))
        assertEquals("a B c", carryOut(Write.Change("b", "B"), "a b c"))
        assertNull(carryOut(Write.Change("b", "B"), "b b"))
        assertNull(carryOut(Write.Change("x", "B"), "b"))
        val id = subjects.create("x")
        assertEquals(1, subjects.write(id, listOf(Write.Add("one"), Write.Change("two", "2"), Write.Add("three"))))
        assertEquals("one\n\nthree", subjects.get(id)!!.mine)
        subjects.saveMine(id, "one\n\nthree", "ONE\n\nthree")
        subjects.saveMine(id, "one\n\nthree", "one\n\nthree\n\nfour")
        assertEquals("ONE\n\nthree\n\nfour", subjects.get(id)!!.mine)
    }

    @Test
    fun `only the link for the notes is accepted`() {
        val token = "ab12".repeat(16)
        val link = SiteLink.parse(" https://notes.example/#t=$token&learn=1\n", allowHttp = false)
        assertEquals("https://notes.example", link.base)
        assertEquals(token, link.token)
        fun refusal(text: String) = try {
            SiteLink.parse(text, allowHttp = false)
            ""
        } catch (e: IllegalArgumentException) {
            e.message!!
        }
        assertTrue("whole website" in refusal("https://notes.example/#t=$token"))
        for (bad in listOf("", "hello world", "http://notes.example/#t=$token&learn=1", "https://notes.example/#learn=1", "https:///#t=$token&learn=1")) {
            assertTrue(bad, "Copy all of it" in refusal(bad))
        }
    }
}
