package com.gptoverlaybar.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SequenceStateMachineTest {
    @Test
    fun happyPathPausesForSelectionThenCompletes() {
        var run = run(SequenceStatus.CAPTURING)
        run = SequenceStateMachine.transition(run, SequenceStatus.EXTRACTING, "extract")
        run = SequenceStateMachine.transition(run, SequenceStatus.WAITING_WORD_SELECTION, "wait")
        assertTrue(SequenceStateMachine.isActive(run.status))
        run = SequenceStateMachine.transition(run, SequenceStatus.GENERATING_CARDS, "cards")
        run = SequenceStateMachine.transition(run, SequenceStatus.COMPLETED, "done")
        assertFalse(SequenceStateMachine.isActive(run.status))
    }

    @Test(expected = IllegalArgumentException::class)
    fun cannotSkipSelection() {
        SequenceStateMachine.transition(
            run(SequenceStatus.EXTRACTING),
            SequenceStatus.GENERATING_CARDS,
            "invalid",
        )
    }

    @Test
    fun failureRemembersRetryStage() {
        val failed = SequenceStateMachine.fail(
            run(SequenceStatus.GENERATING_CARDS),
            SequenceStatus.GENERATING_CARDS,
            "bad json",
        )
        assertEquals(SequenceStatus.FAILED, failed.status)
        assertEquals(SequenceStatus.GENERATING_CARDS, failed.failedAt)
        assertEquals("bad json", failed.error)
    }

    private fun run(status: SequenceStatus) = SequenceRun(
        id = "run-1",
        status = status,
        createdAtEpochMs = 1,
        updatedAtEpochMs = 1,
    )
}
