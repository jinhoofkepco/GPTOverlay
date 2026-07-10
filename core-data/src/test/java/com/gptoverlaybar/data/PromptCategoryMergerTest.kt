package com.gptoverlaybar.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PromptCategoryMergerTest {
    @Test
    fun sameCategoryNameIsShownOnceWithCombinedUniqueItems() {
        val merged = PromptCategoryMerger.mergeByName(
            listOf(
                PromptCategory("math-1", "수학", listOf(PromptItem("a", "문제", "prompt-a"))),
                PromptCategory(
                    "math-2",
                    " 수학 ",
                    listOf(
                        PromptItem("b", "문제", "prompt-a"),
                        PromptItem("c", "풀이", "prompt-c"),
                    ),
                ),
            )
        )

        assertEquals(1, merged.size)
        assertEquals("math-1", merged.single().id)
        assertEquals(listOf("문제", "풀이"), merged.single().items.map { it.name })
    }
}
