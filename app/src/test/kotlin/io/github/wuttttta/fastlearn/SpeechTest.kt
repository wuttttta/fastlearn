package io.github.wuttttta.fastlearn

import io.github.wuttttta.fastlearn.SpeechGate.Change
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTest {
    private fun frame(loudness: Int) = ShortArray(SpeechGate.FRAME) { (if (it % 2 == 0) loudness else -loudness).toShort() }

    /** Feeds [ms] of sound and returns the changes with the time they came at. */
    private fun SpeechGate.hear(loudness: Int, ms: Int) = (1..ms / 20).mapNotNull { i ->
        feed(frame(loudness)).takeIf { it != Change.NONE }?.let { it to i * 20 }
    }

    @Test
    fun `speech opens the gate quickly and a pause closes it`() {
        val gate = SpeechGate()
        assertTrue(gate.hear(40, 3000).isEmpty())
        val (change, at) = gate.hear(1500, 1000).single()
        assertEquals(Change.STARTED, change)
        assertTrue("$at ms", at <= 200)
        assertTrue("a short pause for thought is fine", gate.hear(40, 600).isEmpty())
        assertTrue(gate.hear(1500, 500).isEmpty())
        assertEquals(listOf(Change.ENDED to 800), gate.hear(40, 1000))
        assertFalse(gate.isOpen)
    }

    @Test
    fun `a click or a cough does not open it`() {
        val gate = SpeechGate()
        gate.hear(40, 1000)
        assertTrue(gate.hear(8000, 80).isEmpty())
        assertTrue(gate.hear(40, 1000).isEmpty())
    }

    @Test
    fun `it gets used to steady noise and still hears speech over it`() {
        val gate = SpeechGate()
        gate.hear(40, 1000)
        gate.hear(600, 31_000)
        assertFalse(gate.isOpen)
        assertTrue(gate.hear(600, 20_000).isEmpty())
        assertEquals(Change.STARTED, gate.hear(4000, 1000).first().first)
    }

    private fun spoken(markdown: String, step: Int): List<String> {
        val feed = SentenceFeed()
        return markdown.chunked(step).flatMap(feed::add) + feed.end()
    }

    @Test
    fun `sentences are read one by one, however they arrive`() {
        val answer = "**Entropy** counts the ways, e.g. of `x` or \$n\$. It is 3.5 here!\n\n\$\$\nS = k. \\ln W\n\$\$\n\n- First [point](http://a.b). \n```py\nprint(1). \n```\nThat is all"
        val wanted = listOf("Entropy counts the ways, e.g.", "of x or n. It is 3.5 here!", "First point.", "That is all")
        for (step in 1..40) assertEquals("step $step", wanted.joinToString(" "), spoken(answer, step).joinToString(" "))
        assertTrue(spoken(answer, 5).size >= 4)
        assertTrue(spoken("\$\$x\$\$\n---\n", 3).isEmpty())
    }

    @Test
    fun `the first sentence is ready before the rest arrives`() {
        assertEquals(listOf("This is the first sentence."), SentenceFeed().add("This is the first sentence. And the sec"))
    }

    @Test
    fun `claude can stay silent`() {
        for (step in 1..6) {
            val filter = SkipFilter()
            assertEquals("", "[skip]".chunked(step).joinToString("") { filter.add(it) })
            assertTrue(filter.skipped)
        }
        val filter = SkipFilter()
        assertEquals("[sic] is Latin", "[sic] is Latin".chunked(2).joinToString("") { filter.add(it) })
        assertFalse(filter.skipped)
    }

    @Test
    fun `its own voice is told from the user's`() {
        val said = "Entropy measures how many ways the parts of a system can be arranged."
        assertTrue(isEcho("measures how many ways the parts", said))
        assertTrue("slightly misheard", isEcho("entropy measures how many waves the parts of", said))
        assertFalse(isEcho("wait what does arranged mean here", said))
        assertFalse("reuses its words", isEcho("how can entropy be a system of parts", said))
        assertFalse(isEcho("what is entropy", ""))
        assertTrue(isStop("Stop."))
        assertFalse(isStop("why does it stop here"))
    }

    @Test
    fun `earlier turns are sent as text with one fresh picture`() {
        val talk = Conversation()
        talk.add("what is this", "A cell.")
        talk.add("interrupted", " ")
        val body = JSONObject(Claude.spokenBody("English", talk.messages(), "and that", byteArrayOf(1)))
        val messages = body.getJSONArray("messages")
        assertEquals(3, messages.length())
        assertEquals("A cell.", messages.getJSONObject(1).getString("content"))
        assertEquals(1, Regex("\"type\":\"image\"").findAll(body.toString()).count())
        assertTrue(messages.getJSONObject(2).toString().contains("and that"))
        repeat(50) { talk.add("q$it", "a$it") }
        assertEquals("user", talk.messages().getJSONObject(0).getString("role"))
        assertEquals(24, talk.messages().length())
        assertFalse(Claude.spokenBody("English", talk.messages(), "q", null).contains("\"image\""))
    }
}
