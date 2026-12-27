package io.github.wuttttta.fastlearn

import org.json.JSONArray
import org.json.JSONObject

/**
 * What was asked and answered in this session. Earlier turns are resent as text only: each question
 * carries one fresh picture, which keeps the upload small and quick.
 */
class Conversation {
    private val turns = ArrayDeque<Pair<String, String>>()

    fun add(question: String, answer: String) {
        if (answer.isBlank()) return
        turns.addLast(question to answer)
        while (turns.size > KEPT) turns.removeFirst()
    }

    fun messages(): JSONArray = JSONArray().also { all ->
        for ((question, answer) in turns) {
            all.put(JSONObject().put("role", "user").put("content", question))
            all.put(JSONObject().put("role", "assistant").put("content", answer))
        }
    }

    private companion object {
        const val KEPT = 12
    }
}
