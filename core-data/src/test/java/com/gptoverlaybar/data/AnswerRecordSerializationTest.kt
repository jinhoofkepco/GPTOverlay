package com.gptoverlaybar.data

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnswerRecordSerializationTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun recordSavedBeforeHtmlFieldRemainsReadable() {
        val oldRecord = """
            {
              "id":"answer-old",
              "type":"SINGLE_PROMPT",
              "categoryId":"math",
              "categoryName":"수학",
              "promptItemId":"item",
              "promptItemName":"풀이",
              "prompt":"문제를 풀어줘",
              "response":"기존 일반 답변",
              "capturePath":null,
              "wordCard3Result":null,
              "createdAtEpochMs":1234
            }
        """.trimIndent()

        val decoded = json.decodeFromString<AnswerRecord>(oldRecord)

        assertEquals("기존 일반 답변", decoded.response)
        assertNull(decoded.responseHtml)
    }

    @Test
    fun richHtmlRoundTripsWithPlainTextResponse() {
        val answer = AnswerRecord(
            id = "answer-rich",
            type = AnswerType.SINGLE_PROMPT,
            categoryId = "math",
            categoryName = "수학",
            promptItemId = "item",
            promptItemName = "풀이",
            prompt = "문제를 풀어줘",
            response = "정답은 42입니다.",
            responseHtml = "<h2>풀이</h2><p>정답은 <strong>42</strong>입니다.</p>",
            createdAtEpochMs = 5678,
        )

        val decoded = json.decodeFromString<AnswerRecord>(json.encodeToString(answer))

        assertEquals(answer.response, decoded.response)
        assertEquals(answer.responseHtml, decoded.responseHtml)
    }
}
