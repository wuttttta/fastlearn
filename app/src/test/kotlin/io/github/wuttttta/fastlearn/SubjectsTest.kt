package io.github.wuttttta.fastlearn

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SubjectsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val subjects by lazy { Subjects(folder.root) }

    @Test
    fun `a subject keeps its description, material and notes`() {
        val id = subjects.create("Biology")
        val other = subjects.create("Greek")
        subjects.describe(id, "Exam in May")
        subjects.addMaterial(id, "Chapter 1", "Osmosis moves water.")
        subjects.addMaterial(id, "Chapter \"2\"", "ATP carries energy.")
        val again = Subjects(folder.root)
        assertEquals(listOf("Biology", "Greek"), again.all().map { it.name })
        assertEquals(39, again.get(id)!!.used)
        val told = again.learning(id)!!
        assertEquals("Exam in May", told.about)
        assertTrue(told.material, told.material.contains("<material title=\"Chapter '2'\">\nATP carries energy.\n</material>"))
        assertEquals("", again.learning(other)!!.material)

        subjects.removeMaterial(id, subjects.get(id)!!.materials.first().id)
        subjects.addMaterial(id, "New", "Third")
        assertEquals(listOf("Chapter \"2\"", "New"), subjects.get(id)!!.materials.map { it.name })
        assertFalse(subjects.learning(id)!!.material.contains("Osmosis"))

        subjects.delete(id)
        assertNull(subjects.learning(id))
        subjects.saveNotes(id, "late") // an update that was still under way
        subjects.remember(id, "q", "a")
        assertEquals(listOf("Greek"), subjects.all().map { it.name })
        assertEquals(1, folder.root.listFiles()!!.size)
    }

    @Test
    fun `notes can be undone`() {
        val id = subjects.create("x")
        assertFalse(subjects.hasEarlierNotes(id))
        subjects.saveNotes(id, "good")
        subjects.saveNotes(id, "bad")
        subjects.undoNotes(id)
        assertEquals("good", subjects.get(id)!!.notes)
        subjects.undoNotes(id)
        assertEquals("bad", subjects.get(id)!!.notes)
    }

    @Test
    fun `exchanges wait until they are in the notes`() {
        val id = subjects.create("x")
        subjects.remember(id, "one\ntwo", "\"a\"")
        subjects.remember(id, "nothing came", " ")
        subjects.remember(id, "three", "b")
        assertEquals(listOf("one\ntwo" to "\"a\"", "three" to "b"), subjects.waiting(id))
        subjects.remember(id, "asked meanwhile", "c")
        subjects.forget(id, 2)
        assertEquals(listOf("asked meanwhile" to "c"), subjects.waiting(id))
        repeat(200) { subjects.remember(id, "q$it", "a") }
        assertEquals(80, subjects.waiting(id).size)
        assertEquals("q199", subjects.waiting(id).last().first)
    }

    @Test
    fun `a long file can be used in part`() {
        val draft = Draft("Book.pdf", List(10) { "p".repeat(100) }, "page")
        assertTrue(draft.text(2, 3).startsWith("[page 2]\nppp"))
        val last = draft.lastThatFits(4, 350)
        assertEquals(6, last)
        assertTrue(draft.text(4, last).length <= 350 && draft.text(4, last + 1).length > 350)
        assertEquals(0, draft.lastThatFits(1, 50))
        assertEquals(10, draft.lastThatFits(9, 10_000))

        val text = (1..900).joinToString("\n") { "line number $it" }
        val parts = Draft.ofText("a.txt", text)
        assertTrue(parts.pages.size > 3 && parts.pages.all { it.length <= 3001 })
        assertEquals(text, parts.text())
        assertEquals("x".repeat(7000), Draft.ofText("b", "x".repeat(7000)).text())
    }

    @Test
    fun `files are told apart by their content`() {
        fun file(name: String, bytes: ByteArray) = File(folder.newFolder(), name).apply { writeBytes(bytes) }
        fun zip(name: String, entry: String, text: String) = File(folder.newFolder(), name).also { f ->
            ZipOutputStream(f.outputStream()).use { it.putNextEntry(ZipEntry(entry)); it.write(text.toByteArray()) }
        }
        assertEquals(MaterialReader.Kind.PDF, MaterialReader.kindOf(file("a.txt", "%PDF-1.7 ...".toByteArray())))
        assertEquals(MaterialReader.Kind.TEXT, MaterialReader.kindOf(file("a", "caffè".toByteArray())))
        assertEquals(MaterialReader.Kind.OTHER, MaterialReader.kindOf(file("a.jpg", byteArrayOf(-1, -40, 0, 1))))
        assertEquals(MaterialReader.Kind.OTHER, MaterialReader.kindOf(zip("a.xlsx", "xl/workbook.xml", "x")))
        val word = zip(
            "a.docx", "word/document.xml",
            """<w:p><w:r><w:t>Salt &amp; water</w:t><w:tab/><w:t xml:space="preserve"> mix</w:t></w:r></w:p><w:p><w:tabs/><w:t>&lt;b&gt;</w:t></w:p>""",
        )
        assertEquals(MaterialReader.Kind.WORD, MaterialReader.kindOf(word))
        assertEquals("Salt & water\t mix\n<b>\n", MaterialReader.wordText(word))
        assertEquals("caffè", MaterialReader.decode("caffè".toByteArray(charset("windows-1252"))))
    }

    @Test
    fun `claude gets the material once and the notes separately`() {
        val learning = Learning("1", "Biology", "Exam in May", "<material>Osmosis</material>", "Knows cells", "My own page")
        val asked = JSONObject(Claude.spokenBody("English", JSONArray(), "what is this", byteArrayOf(1), learning))
        val system = asked.getJSONArray("system")
        assertEquals(4, system.length())
        assertFalse(system.getJSONObject(0).has("cache_control"))
        assertEquals("<material>Osmosis</material>", system.getJSONObject(1).getString("text"))
        assertEquals("1h", system.getJSONObject(1).getJSONObject("cache_control").getString("ttl"))
        assertTrue(system.getJSONObject(2).getString("text").let { "Exam in May" in it && "Knows cells" in it })

        assertEquals("<my_notes>\nMy own page\n</my_notes>", system.getJSONObject(3).getString("text"))
        assertFalse("changes at any time", system.getJSONObject(3).getJSONObject("cache_control").has("ttl"))
        assertTrue("may write", "<note>" in system.getJSONObject(0).getString("text"))

        val ahead = JSONObject(Claude.readAheadBody("English", learning))
        assertEquals("has to be the same to be found again", system.toString(), ahead.getJSONArray("system").toString())
        assertEquals(asked.getJSONObject("output_config").toString(), ahead.getJSONObject("output_config").toString())
        assertEquals(0, ahead.getInt("max_tokens"))
        assertFalse(ahead.has("stream"))

        val bare = Learning("1", "Biology", "", "", "")
        val marked = JSONObject(Claude.body("English", byteArrayOf(1), null, bare)).getJSONArray("system")
        assertEquals(3, marked.length())
        assertFalse("nobody can ask for it there", "<note>" in marked.getJSONObject(0).getString("text"))
        val notes = Claude.notesBody(Subject("1", "Biology", "", emptyList(), "old"), listOf("why" to "because"))
        assertTrue("Learner: why" in notes && "Tutor: because" in notes && "old" in notes)
    }
}
