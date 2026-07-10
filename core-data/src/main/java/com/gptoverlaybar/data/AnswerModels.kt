package com.gptoverlaybar.data

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
enum class AnswerType { SINGLE_PROMPT, WORD_CARD_3 }

@Serializable
data class WordCard3AnswerResult(
    val pages: List<PassagePage> = emptyList(),
    val passage: String = "",
    val candidates: List<WordCandidate> = emptyList(),
    val cards: List<WordCardResult> = emptyList(),
    val checks: List<ComprehensionCheck> = emptyList(),
)

@Serializable
data class AnswerRecord(
    val id: String,
    val type: AnswerType,
    val categoryId: String,
    val categoryName: String,
    val promptItemId: String,
    val promptItemName: String,
    val prompt: String,
    val response: String,
    val responseHtml: String? = null,
    val capturePath: String? = null,
    val wordCard3Result: WordCard3AnswerResult? = null,
    val createdAtEpochMs: Long,
)

interface AnswerRepository {
    val answers: Flow<List<AnswerRecord>>
    suspend fun upsert(answer: AnswerRecord)
    suspend fun delete(id: String)
    suspend fun clear()
}
