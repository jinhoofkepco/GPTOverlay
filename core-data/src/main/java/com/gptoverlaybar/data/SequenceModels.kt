package com.gptoverlaybar.data

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

object BuiltInSequences {
    const val WORD_CARD_3 = "word-card-3"
    const val WORD_CARD_3_CATEGORY_ID = "english"
    const val WORD_CARD_3_ITEM_ID = "english-word-card-3"
}

@Serializable
enum class SequenceStatus {
    CAPTURING,
    EXTRACTING,
    WAITING_WORD_SELECTION,
    AUTO_SELECTING,
    GENERATING_CARDS,
    GENERATING_CHECKS,
    COMPLETED,
    FAILED,
    CANCELLED,
}

@Serializable
data class PassagePage(
    val pageNumber: Int,
    val lines: List<String>,
)

@Serializable
data class WordCandidate(
    val id: String,
    val word: String,
    val sourceSentence: String,
    val selected: Boolean = false,
)

@Serializable
data class WordCardExample(
    val en: String,
    val ko: String,
    val noteKo: String = "",
)

@Serializable
data class WordCardResult(
    val id: String,
    val word: String,
    val meaningKo: List<String>,
    val structureKo: List<String>,
    val examples: List<WordCardExample>,
)

@Serializable
data class ComprehensionCheck(
    val id: String,
    val question: String,
    val choices: List<String>,
    val answer: String,
)

@Serializable
data class SequenceRun(
    val id: String,
    val sequenceId: String = BuiltInSequences.WORD_CARD_3,
    val status: SequenceStatus,
    val message: String = "",
    val customPrompt: String = "",
    val captureMode: PromptCaptureMode = PromptCaptureMode.REGION,
    val stageOnePrompt: String = "",
    val stageTwoPrompt: String = "",
    val categoryId: String = BuiltInSequences.WORD_CARD_3_CATEGORY_ID,
    val categoryName: String = "영어",
    val promptItemId: String = BuiltInSequences.WORD_CARD_3_ITEM_ID,
    val promptItemName: String = "단카3",
    val capturePath: String? = null,
    val pages: List<PassagePage> = emptyList(),
    val passage: String = "",
    val candidates: List<WordCandidate> = emptyList(),
    val cards: List<WordCardResult> = emptyList(),
    val checks: List<ComprehensionCheck> = emptyList(),
    val rawExtractionResponse: String = "",
    val rawCardsResponse: String = "",
    val rawChecksResponse: String = "",
    val failedAt: SequenceStatus? = null,
    val error: String? = null,
    val userInteracted: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

interface SequenceRepository {
    val currentRun: Flow<SequenceRun?>
    suspend fun saveRun(run: SequenceRun)
    suspend fun clearRun()
}
