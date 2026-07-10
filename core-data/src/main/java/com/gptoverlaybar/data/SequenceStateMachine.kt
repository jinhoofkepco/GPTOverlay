package com.gptoverlaybar.data

object SequenceStateMachine {
    fun transition(
        run: SequenceRun,
        next: SequenceStatus,
        message: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): SequenceRun {
        require(next in allowedNext(run.status)) {
            "허용되지 않은 시퀀스 전이입니다: ${run.status} -> $next"
        }
        return run.copy(
            status = next,
            message = message,
            error = null,
            failedAt = null,
            updatedAtEpochMs = nowEpochMs,
        )
    }

    fun fail(
        run: SequenceRun,
        failedAt: SequenceStatus,
        error: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): SequenceRun = run.copy(
        status = SequenceStatus.FAILED,
        message = "오류가 발생했습니다.",
        failedAt = failedAt,
        error = error,
        updatedAtEpochMs = nowEpochMs,
    )

    fun isActive(status: SequenceStatus): Boolean = status !in setOf(
        SequenceStatus.COMPLETED,
        SequenceStatus.FAILED,
        SequenceStatus.CANCELLED,
    )

    private fun allowedNext(status: SequenceStatus): Set<SequenceStatus> = when (status) {
        SequenceStatus.CAPTURING -> setOf(SequenceStatus.EXTRACTING, SequenceStatus.FAILED, SequenceStatus.CANCELLED)
        SequenceStatus.EXTRACTING -> setOf(SequenceStatus.WAITING_WORD_SELECTION, SequenceStatus.FAILED, SequenceStatus.CANCELLED)
        SequenceStatus.WAITING_WORD_SELECTION -> setOf(
            SequenceStatus.AUTO_SELECTING,
            SequenceStatus.GENERATING_CARDS,
            SequenceStatus.FAILED,
            SequenceStatus.CANCELLED,
        )
        SequenceStatus.AUTO_SELECTING -> setOf(SequenceStatus.GENERATING_CARDS, SequenceStatus.FAILED, SequenceStatus.CANCELLED)
        SequenceStatus.GENERATING_CARDS -> setOf(
            SequenceStatus.GENERATING_CHECKS,
            SequenceStatus.COMPLETED,
            SequenceStatus.FAILED,
            SequenceStatus.CANCELLED,
        )
        SequenceStatus.GENERATING_CHECKS -> setOf(SequenceStatus.COMPLETED, SequenceStatus.FAILED, SequenceStatus.CANCELLED)
        SequenceStatus.FAILED -> setOf(
            SequenceStatus.CAPTURING,
            SequenceStatus.EXTRACTING,
            SequenceStatus.WAITING_WORD_SELECTION,
            SequenceStatus.AUTO_SELECTING,
            SequenceStatus.GENERATING_CARDS,
            SequenceStatus.GENERATING_CHECKS,
            SequenceStatus.CANCELLED,
        )
        SequenceStatus.COMPLETED, SequenceStatus.CANCELLED -> setOf(SequenceStatus.CAPTURING)
    }
}
