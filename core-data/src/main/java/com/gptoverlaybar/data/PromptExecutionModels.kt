package com.gptoverlaybar.data

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
enum class PromptCaptureMode { REGION, FULL_SCREEN }

@Serializable
enum class PromptExecutionType { SINGLE, WORD_CARD_3 }

@Serializable
data class PromptStageConfig(
    val id: String,
    val name: String,
    val prompt: String,
)

@Serializable
data class PromptExecutionConfig(
    val promptItemId: String,
    val captureMode: PromptCaptureMode = PromptCaptureMode.REGION,
    val executionType: PromptExecutionType = PromptExecutionType.SINGLE,
    val stages: List<PromptStageConfig> = emptyList(),
) {
    fun stage(id: String): PromptStageConfig? = stages.firstOrNull { it.id == id }
}

object PromptExecutionDefaults {
    fun forItem(promptItemId: String): PromptExecutionConfig {
        return if (promptItemId == BuiltInSequences.WORD_CARD_3_ITEM_ID) {
            wordCard3
        } else {
            PromptExecutionConfig(
                promptItemId = promptItemId,
                captureMode = PromptCaptureMode.REGION,
            )
        }
    }

    val wordCard3 = PromptExecutionConfig(
        promptItemId = BuiltInSequences.WORD_CARD_3_ITEM_ID,
        captureMode = PromptCaptureMode.REGION,
        executionType = PromptExecutionType.WORD_CARD_3,
        stages = listOf(
            PromptStageConfig(
                id = WordCard3Prompts.STAGE_EXTRACT,
                name = "1단계 - 지문과 단어 후보",
                prompt = WordCard3Prompts.defaultStageOnePrompt,
            ),
            PromptStageConfig(
                id = WordCard3Prompts.STAGE_CARDS,
                name = "2단계 - 단어와 문장 설명",
                prompt = WordCard3Prompts.defaultStageTwoPrompt,
            ),
        ),
    )

    val seeded = listOf(
        forItem("math-bull-exploration"),
        wordCard3,
    )
}

interface PromptExecutionRepository {
    val configs: Flow<List<PromptExecutionConfig>>
    suspend fun upsert(config: PromptExecutionConfig)
    suspend fun delete(promptItemId: String)
}
