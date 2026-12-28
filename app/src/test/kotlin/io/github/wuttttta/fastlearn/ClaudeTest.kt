package io.github.wuttttta.fastlearn

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ClaudeTest {
    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    private class Outcome : Claude.Listener {
        val text = StringBuilder()
        var note: String? = null
        var problem: Problem? = null
        var ends = 0
        val finished = CountDownLatch(1)
        override fun onText(piece: String) { text.append(piece) }
        override fun onDone(note: String?) { this.note = note; end() }
        override fun onProblem(problem: Problem) { this.problem = problem; end() }
        private fun end() { ends++; finished.countDown() }
    }

    private fun ask(response: MockResponse): Outcome {
        server.enqueue(response)
        val outcome = Outcome()
        Claude(server.url("/").toString().trimEnd('/')).ask("sk-test", Claude.body("English", byteArrayOf(1), byteArrayOf(2)), outcome)
        assertTrue(outcome.finished.await(10, TimeUnit.SECONDS))
        assertEquals(1, outcome.ends)
        return outcome
    }

    private fun event(json: String) = "event: x\ndata: $json\n\n"
    private fun text(s: String) = event("""{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":${JSONObject.quote(s)}}}""")
    private fun stop(reason: String) = event("""{"type":"message_delta","delta":{"stop_reason":"$reason"},"usage":{"output_tokens":5}}""") + event("""{"type":"message_stop"}""")
    private fun stream(body: String) = MockResponse().setHeader("content-type", "text/event-stream").setBody(body)
    private fun error(status: Int, type: String, message: String) =
        MockResponse().setResponseCode(status).setBody("""{"type":"error","error":{"type":"$type","message":"$message"}}""")

    @Test
    fun `streams text and skips thinking and pings`() {
        val out = ask(
            stream(
                event("""{"type":"message_start","message":{}}""") + event("""{"type":"ping"}""") +
                    event("""{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"s"}}""") +
                    text("Hé ") + text("**x**\n") + stop("end_turn"),
            ),
        )
        assertEquals("Hé **x**\n", out.text.toString())
        assertNull(out.note)
        assertNull(out.problem)
    }

    @Test
    fun `sends the documented request`() {
        ask(stream(text("a") + stop("end_turn")))
        val sent = server.takeRequest()
        assertEquals("/v1/messages", sent.path)
        assertEquals("sk-test", sent.getHeader("x-api-key"))
        assertEquals("2026-10-21", sent.getHeader("anthropic-version"))
        val body = JSONObject(sent.body.readUtf8())
        assertEquals(Claude.MODEL, body.getString("model"))
        assertTrue(body.getBoolean("stream"))
        val content = body.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals(listOf("text", "image", "text", "image", "text"), List(content.length()) { content.getJSONObject(it).getString("type") })
        assertEquals("Ag==", content.getJSONObject(1).getJSONObject("source").getString("data"))
        assertEquals("AQ==", content.getJSONObject(3).getJSONObject("source").getString("data"))
    }

    @Test
    fun `cut off, refused and broken answers are reported`() {
        assertTrue(ask(stream(text("a") + stop("max_tokens"))).note!!.contains("cut off"))
        assertTrue(ask(stream(stop("refusal"))).note!!.contains("declined"))
        assertTrue(ask(stream(text("a"))).problem!!.text.contains("broke"))
        val overloaded = ask(stream(text("a") + event("""{"type":"error","error":{"type":"overloaded_error","message":"m"}}""")))
        assertEquals("a", overloaded.text.toString())
        assertTrue(overloaded.problem!!.text.contains("overloaded"))
    }

    @Test
    fun `each failure has its own message`() {
        val badKey = ask(error(401, "authentication_error", "invalid x-api-key")).problem!!
        assertTrue(badKey.needsKey)
        val limited = ask(error(429, "rate_limit_error", "m").setHeader("retry-after", "7")).problem!!
        assertTrue(limited.text.contains("7 s"))
        assertFalse(limited.needsKey)
        assertTrue(ask(error(400, "invalid_request_error", "Your credit balance is too low")).problem!!.text.contains("credit"))
        assertTrue(ask(error(400, "invalid_request_error", "image bad")).problem!!.text.contains("image bad"))
        assertTrue(ask(MockResponse().setResponseCode(529).setBody("<html>")).problem!!.text.contains("overloaded"))
        assertTrue(ask(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)).problem!!.text.contains("connection"))
    }

    @Test
    fun `no network is said plainly`() {
        val outcome = Outcome()
        Claude("http://nowhere.invalid").ask("k", "{}", outcome)
        assertTrue(outcome.finished.await(20, TimeUnit.SECONDS))
        assertEquals("No internet connection.", outcome.problem!!.text)
    }

    @Test
    fun `a cancelled question reports nothing`() {
        server.enqueue(stream(text("a") + stop("end_turn")).setHeadersDelay(1, TimeUnit.SECONDS))
        val outcome = Outcome()
        val call = Claude(server.url("/").toString().trimEnd('/')).ask("k", "{}", outcome)
        server.takeRequest()
        call.cancel()
        assertFalse(outcome.finished.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun `the website's tutor is told the same as the app's`() {
        fun shared(name: String) = java.io.File("../tutor/$name").readText().trim()
        val hint = "tutor/ is what the website reads: change both together"
        assertEquals(hint, shared("learning.md"), Claude.learningPrompt("{subject}"))
        assertEquals(hint, shared("writing.md"), Claude.WRITING)
        assertEquals(hint, shared("notes.md"), Claude.notesPrompt("{subject}"))
    }
}
