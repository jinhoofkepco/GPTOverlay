package com.gptoverlaybar.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponseCompletionDetectorTest {
    private val before = snapshot(count = 1, text = "old")

    @Test
    fun newResponseUsesCountOrHashChange() {
        assertTrue(ResponseCompletionDetector.isNew(before, snapshot(count = 2, text = "answer")))
        assertTrue(ResponseCompletionDetector.isNew(before, snapshot(count = 1, text = "changed")))
        assertFalse(ResponseCompletionDetector.isNew(before, before))
    }

    @Test
    fun actionsReadyCompletesImmediately() {
        val current = snapshot(count = 2, text = "answer", actions = true)
        assertEquals(
            GatewayCompletion.ACTIONS_READY,
            ResponseCompletionDetector.completion(current, true, 0, 4_000),
        )
    }

    @Test
    fun stableTextCompletesOnlyWhenNotUploadingOrGenerating() {
        assertEquals(
            GatewayCompletion.TEXT_STABLE,
            ResponseCompletionDetector.completion(snapshot(2, "answer"), true, 4_000, 4_000),
        )
        assertNull(
            ResponseCompletionDetector.completion(
                snapshot(2, "answer", stop = true), true, 8_000, 4_000
            )
        )
        assertNull(
            ResponseCompletionDetector.completion(
                snapshot(2, "answer", uploading = true), true, 8_000, 4_000
            )
        )
    }

    private fun snapshot(
        count: Int,
        text: String,
        actions: Boolean = false,
        stop: Boolean = false,
        uploading: Boolean = false,
    ) = ResponseSnapshot(
        assistantCount = count,
        text = text,
        hash = "${text.length}:$text",
        actionsReady = actions,
        stopVisible = stop,
        uploadingVisible = uploading,
    )
}
