package com.gptoverlaybar.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptExecutionConfigTest {
    @Test
    fun wordCard3DefaultContainsExactlyTwoEditableStages() {
        val config = PromptExecutionDefaults.wordCard3

        assertEquals(PromptExecutionType.WORD_CARD_3, config.executionType)
        assertEquals(PromptCaptureMode.REGION, config.captureMode)
        assertEquals(2, config.stages.size)
        assertTrue(config.stage(WordCard3Prompts.STAGE_EXTRACT)?.prompt?.isNotBlank() == true)
        assertTrue(config.stage(WordCard3Prompts.STAGE_CARDS)?.prompt?.isNotBlank() == true)
    }

    @Test
    fun stageTwoRendererReplacesBothRequiredPlaceholders() {
        val rendered = WordCard3Prompts.renderStageTwo(
            template = WordCard3Prompts.defaultStageTwoPrompt,
            passage = "The robot carries a cup.",
            selected = listOf(WordCandidate("c1", "carry", "The robot carries a cup.")),
        )

        assertFalse(rendered.contains(WordCard3Prompts.PASSAGE_PLACEHOLDER))
        assertFalse(rendered.contains(WordCard3Prompts.SELECTED_WORDS_PLACEHOLDER))
        assertTrue(rendered.contains("The robot carries a cup."))
        assertTrue(rendered.contains("\"word\":\"carry\""))
    }
}
