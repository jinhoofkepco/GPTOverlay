package com.gptoverlaybar.app

import com.gptoverlaybar.capture.CaptureSelectionMode
import com.gptoverlaybar.data.AnswerRecord
import com.gptoverlaybar.data.AnswerRepository
import com.gptoverlaybar.data.AnswerType
import com.gptoverlaybar.data.PromptCaptureMode
import com.gptoverlaybar.data.PromptExecutionConfig
import com.gptoverlaybar.data.SequenceRepository
import com.gptoverlaybar.data.SequenceRun
import com.gptoverlaybar.data.SequenceStateMachine
import com.gptoverlaybar.data.SequenceStatus
import com.gptoverlaybar.data.WordCandidate
import com.gptoverlaybar.data.WordCard3AnswerResult
import com.gptoverlaybar.data.WordCard3Parser
import com.gptoverlaybar.data.WordCard3Prompts
import com.gptoverlaybar.debug.DebugLog
import com.gptoverlaybar.gateway.GatewayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.ceil

interface SequenceUiController {
    fun showSequence()
}

class WordCard3SequenceCoordinator(
    private val sendCoordinator: SendCoordinator,
    private val gateway: GatewayController,
    private val repository: SequenceRepository,
    private val answerRepository: AnswerRepository,
    private val uiController: SequenceUiController,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val operationMutex = Mutex()
    private val parser = WordCard3Parser()
    private var autoSelectionJob: Job? = null
    @Volatile
    private var activePipelineJob: Job? = null

    fun launchOperation(operation: suspend WordCard3SequenceCoordinator.() -> Unit): Job =
        scope.launch {
            operation()
        }

    suspend fun hasActiveRun(): Boolean {
        val run = repository.currentRun.first() ?: return false
        return SequenceStateMachine.isActive(run.status)
    }

    suspend fun start(config: PromptExecutionConfig, metadata: AnswerMetadata) {
        val stageOne = config.stage(WordCard3Prompts.STAGE_EXTRACT)?.prompt
            ?.takeIf { it.isNotBlank() }
            ?: WordCard3Prompts.defaultStageOnePrompt
        val stageTwo = config.stage(WordCard3Prompts.STAGE_CARDS)?.prompt
            ?.takeIf { it.isNotBlank() }
            ?: WordCard3Prompts.defaultStageTwoPrompt
        startConfigured(config.captureMode, stageOne, stageTwo, metadata)
    }

    private suspend fun startConfigured(
        captureMode: PromptCaptureMode,
        stageOnePrompt: String,
        stageTwoPrompt: String,
        metadata: AnswerMetadata,
    ) {
        operationMutex.withLock {
            val existing = repository.currentRun.first()
            if (existing != null && SequenceStateMachine.isActive(existing.status)) {
                DebugLog.e("WordCard3Sequence", "start rejected activeRun=${existing.id} status=${existing.status}")
                uiController.showSequence()
                throw IllegalStateException("진행 중인 단카3 작업을 먼저 완료하거나 취소해 주세요.")
            }
            val pipelineJob = currentCoroutineContext()[Job]
            activePipelineJob = pipelineJob
            val now = System.currentTimeMillis()
            var run = SequenceRun(
                id = "word-card-3-${UUID.randomUUID()}",
                status = SequenceStatus.CAPTURING,
                message = "영어 지문 화면을 캡처해 주세요.",
                captureMode = captureMode,
                stageOnePrompt = stageOnePrompt.trim(),
                stageTwoPrompt = stageTwoPrompt.trim(),
                categoryId = metadata.categoryId,
                categoryName = metadata.categoryName,
                promptItemId = metadata.promptItemId,
                promptItemName = metadata.promptItemName,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            )
            repository.saveRun(run)
            DebugLog.d("WordCard3Sequence", "started run=${run.id}")
            try {
                val captured = sendCoordinator.captureForSequence(
                    run.id,
                    run.captureMode.toCaptureSelectionMode(),
                )
                run = SequenceStateMachine.transition(
                    run.copy(capturePath = captured.path),
                    SequenceStatus.EXTRACTING,
                    "영어 지문과 단어 후보를 찾고 있습니다.",
                )
                repository.saveRun(run)
                extractAndWaitForSelection(run, captured.imageBase64)
            } catch (tr: CancellationException) {
                withContext(NonCancellable) {
                    cancelRun(run.id, "캡처 또는 단카3 작업이 취소됐습니다.")
                }
                DebugLog.d("WordCard3Sequence", "pipeline cancelled run=${run.id} stage=${run.status}")
            } catch (tr: Throwable) {
                withContext(NonCancellable) { failRun(run, run.status, tr) }
                throw tr
            } finally {
                if (activePipelineJob === pipelineJob) activePipelineJob = null
            }
        }
    }

    suspend fun submitSelection(candidateIds: Set<String>) {
        autoSelectionJob?.cancel()
        withTrackedPipeline {
            operationMutex.withLock {
                val run = requireWaitingRun()
                val selected = run.candidates.filter { it.id in candidateIds }
                require(selected.isNotEmpty()) { "설명받을 단어를 하나 이상 선택해 주세요." }
                DebugLog.d("WordCard3Sequence", "manual selection run=${run.id} count=${selected.size}")
                generateCards(run, selected)
            }
        }
    }

    suspend fun markSelectionInteracted() {
        autoSelectionJob?.cancel()
        operationMutex.withLock {
            val run = repository.currentRun.first() ?: return
            if (run.status != SequenceStatus.WAITING_WORD_SELECTION || run.userInteracted) return
            repository.saveRun(
                run.copy(userInteracted = true, updatedAtEpochMs = System.currentTimeMillis())
            )
            DebugLog.d("WordCard3Sequence", "selection interaction started run=${run.id}; auto timer cancelled")
        }
    }

    suspend fun updateDraftSelection(candidateIds: Set<String>) {
        autoSelectionJob?.cancel()
        operationMutex.withLock {
            val run = requireWaitingRun()
            val next = run.copy(
                candidates = run.candidates.map { it.copy(selected = it.id in candidateIds) },
                userInteracted = true,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            repository.saveRun(next)
            DebugLog.d("WordCard3Sequence", "draft selection saved run=${run.id} count=${candidateIds.size}")
        }
    }

    suspend fun autoSelectNow() {
        val currentJob = currentCoroutineContext()[Job]
        if (autoSelectionJob !== currentJob) autoSelectionJob?.cancel()
        withTrackedPipeline {
            operationMutex.withLock {
                val run = requireWaitingRun()
                autoSelectAndContinue(run)
            }
        }
    }

    suspend fun cancelCurrent() {
        autoSelectionJob?.cancel()
        val pipelineJob = activePipelineJob
        if (pipelineJob?.isActive == true && pipelineJob !== currentCoroutineContext()[Job]) {
            DebugLog.d("WordCard3Sequence", "cancelling active pipeline job")
            pipelineJob.cancel(CancellationException("사용자가 단카3 작업을 취소했습니다."))
        }
        withContext(NonCancellable) {
            val run = repository.currentRun.first() ?: return@withContext
            cancelRun(run.id, "단카3 작업을 취소했습니다.")
        }
    }

    suspend fun retryCurrent() {
        autoSelectionJob?.cancel()
        var restart: RestartSpec? = null
        withTrackedPipeline {
            operationMutex.withLock {
                val failed = repository.currentRun.first()
                    ?: throw IllegalStateException("다시 시도할 단카3 작업이 없습니다.")
                require(failed.status == SequenceStatus.FAILED) { "실패한 단카3 작업만 다시 시도할 수 있습니다." }
                val retryStage = failed.failedAt ?: SequenceStatus.CAPTURING
                DebugLog.d("WordCard3Sequence", "retry run=${failed.id} stage=$retryStage")
                try {
                    when (retryStage) {
                        SequenceStatus.EXTRACTING -> {
                            val path = requireNotNull(failed.capturePath) { "저장된 캡처 경로가 없습니다." }
                            val retry = SequenceStateMachine.transition(
                                failed,
                                SequenceStatus.EXTRACTING,
                                "저장된 화면에서 지문 추출을 다시 시도합니다.",
                            )
                            repository.saveRun(retry)
                            extractAndWaitForSelection(retry, sendCoordinator.loadCaptureBase64(path))
                        }
                        SequenceStatus.AUTO_SELECTING -> {
                            val waiting = SequenceStateMachine.transition(
                                failed,
                                SequenceStatus.WAITING_WORD_SELECTION,
                                "단어를 선택해 주세요.",
                            )
                            repository.saveRun(waiting)
                            gateway.closePanel()
                            uiController.showSequence()
                            scheduleAutoSelection()
                        }
                        SequenceStatus.GENERATING_CARDS, SequenceStatus.GENERATING_CHECKS -> {
                            val selected = failed.candidates.filter { it.selected }
                            require(selected.isNotEmpty()) { "저장된 선택 단어가 없습니다." }
                            generateCards(failed, selected)
                        }
                        else -> restart = RestartSpec(
                            captureMode = failed.captureMode,
                            stageOnePrompt = failed.stageOnePrompt.ifBlank { WordCard3Prompts.defaultStageOnePrompt },
                            stageTwoPrompt = failed.stageTwoPrompt.ifBlank { WordCard3Prompts.defaultStageTwoPrompt },
                            metadata = AnswerMetadata(
                                categoryId = failed.categoryId,
                                categoryName = failed.categoryName,
                                promptItemId = failed.promptItemId,
                                promptItemName = failed.promptItemName,
                            ),
                        )
                    }
                } catch (tr: CancellationException) {
                    withContext(NonCancellable) { cancelRun(failed.id, "단카3 다시 시도가 취소됐습니다.") }
                } catch (tr: Throwable) {
                    failRun(failed, retryStage, tr)
                    throw tr
                }
            }
        }
        restart?.let {
            startConfigured(it.captureMode, it.stageOnePrompt, it.stageTwoPrompt, it.metadata)
        }
    }

    fun resumePending() {
        scope.launch {
            operationMutex.withLock {
                val run = repository.currentRun.first() ?: return@withLock
                when (run.status) {
                    SequenceStatus.WAITING_WORD_SELECTION -> {
                        DebugLog.d("WordCard3Sequence", "resuming selection run=${run.id}")
                        uiController.showSequence()
                        if (!run.userInteracted) scheduleAutoSelection()
                    }
                    SequenceStatus.CAPTURING,
                    SequenceStatus.EXTRACTING,
                    SequenceStatus.AUTO_SELECTING,
                    SequenceStatus.GENERATING_CARDS,
                    SequenceStatus.GENERATING_CHECKS -> {
                        val failed = SequenceStateMachine.fail(
                            run,
                            run.status,
                            "앱이 작업 도중 다시 시작되었습니다. 다시 시도를 눌러 이어가 주세요.",
                        )
                        repository.saveRun(failed)
                        DebugLog.e("WordCard3Sequence", "interrupted run recovered id=${run.id} stage=${run.status}")
                        uiController.showSequence()
                    }
                    else -> Unit
                }
            }
        }
    }

    private suspend fun extractAndWaitForSelection(run: SequenceRun, imageBase64: String) {
        DebugLog.d("WordCard3Sequence", "extraction query run=${run.id} imageChars=${imageBase64.length}")
        val response = gateway.query(
            prompt = run.stageOnePrompt.ifBlank { WordCard3Prompts.defaultStageOnePrompt },
            imageBase64 = imageBase64,
        )
        currentCoroutineContext().ensureActive()
        val extraction = parser.parseExtraction(response.text)
        val waiting = SequenceStateMachine.transition(
            run.copy(
                pages = extraction.pages,
                passage = extraction.passage,
                candidates = extraction.candidates,
                rawExtractionResponse = response.text,
            ),
            SequenceStatus.WAITING_WORD_SELECTION,
            "설명받을 단어를 선택해 주세요.",
        )
        repository.saveRun(waiting)
        DebugLog.d(
            "WordCard3Sequence",
            "extraction parsed run=${run.id} pages=${waiting.pages.size} candidates=${waiting.candidates.size}"
        )
        gateway.closePanel()
        uiController.showSequence()
        scheduleAutoSelection()
    }

    private suspend fun autoSelectAndContinue(run: SequenceRun) {
        val target = ceil(run.candidates.size * AUTO_SELECTION_RATIO).toInt()
            .coerceIn(1, run.candidates.size)
        val selecting = SequenceStateMachine.transition(
            run,
            SequenceStatus.AUTO_SELECTING,
            "난이도가 높은 단어 $target 개를 자동으로 고르고 있습니다.",
        )
        repository.saveRun(selecting)
        val selected = run.candidates.take(target)
        DebugLog.d("WordCard3Sequence", "auto selection completed run=${run.id} count=${selected.size}")
        generateCards(selecting, selected)
    }

    private suspend fun generateCards(run: SequenceRun, selected: List<WordCandidate>) {
        val selectedIds = selected.map { it.id }.toSet()
        var working = run.copy(
            candidates = run.candidates.map { it.copy(selected = it.id in selectedIds) },
        )
        working = SequenceStateMachine.transition(
            working,
            SequenceStatus.GENERATING_CARDS,
            "선택한 단어 ${selected.size}개의 뜻과 문장 설명을 만들고 있습니다.",
        )
        repository.saveRun(working)
        DebugLog.d("WordCard3Sequence", "cards query run=${run.id} count=${selected.size}")
        try {
            val response = gateway.query(
                WordCard3Prompts.renderStageTwo(
                    template = working.stageTwoPrompt.ifBlank { WordCard3Prompts.defaultStageTwoPrompt },
                    passage = working.passage,
                    selected = selected,
                ),
                imageBase64 = null,
            )
            currentCoroutineContext().ensureActive()
            val cards = parser.parseCards(response.text, selected)
            val completed = SequenceStateMachine.transition(
                working.copy(cards = cards, rawCardsResponse = response.text),
                SequenceStatus.COMPLETED,
                "단어 ${cards.size}개의 설명을 완성했습니다.",
            )
            repository.saveRun(completed)
            runCatching {
                answerRepository.upsert(
                    AnswerRecord(
                        id = "answer-${completed.id}",
                        type = AnswerType.WORD_CARD_3,
                        categoryId = completed.categoryId,
                        categoryName = completed.categoryName,
                        promptItemId = completed.promptItemId,
                        promptItemName = completed.promptItemName,
                        prompt = completed.stageOnePrompt + "\n\n--- 2단계 ---\n\n" + completed.stageTwoPrompt,
                        response = response.text,
                        capturePath = completed.capturePath,
                        wordCard3Result = WordCard3AnswerResult(
                            pages = completed.pages,
                            passage = completed.passage,
                            candidates = completed.candidates,
                            cards = completed.cards,
                            checks = completed.checks,
                        ),
                        createdAtEpochMs = completed.updatedAtEpochMs,
                    )
                )
            }.onFailure { tr ->
                DebugLog.e("WordCard3Sequence", "failed to save answer history run=${run.id}", tr)
            }
            gateway.closePanel()
            uiController.showSequence()
            DebugLog.d("WordCard3Sequence", "completed run=${run.id} cards=${cards.size} stages=2")
        } catch (tr: CancellationException) {
            withContext(NonCancellable) { cancelRun(working.id, "단카3 2단계 생성을 취소했습니다.") }
            DebugLog.d("WordCard3Sequence", "cards query cancelled run=${working.id}")
        } catch (tr: Throwable) {
            failRun(working, SequenceStatus.GENERATING_CARDS, tr)
            throw tr
        }
    }

    private suspend fun failRun(run: SequenceRun, stage: SequenceStatus, tr: Throwable) {
        withContext(NonCancellable) {
            val latest = repository.currentRun.first()
            if (latest?.id != run.id || latest.status == SequenceStatus.CANCELLED) return@withContext
            val message = tr.message ?: "알 수 없는 오류"
            repository.saveRun(SequenceStateMachine.fail(latest, stage, message))
            gateway.closePanel()
            uiController.showSequence()
            DebugLog.e("WordCard3Sequence", "failed run=${run.id} stage=$stage message=$message", tr)
        }
    }

    private suspend fun cancelRun(runId: String, message: String) {
        val latest = repository.currentRun.first()
        if (latest?.id != runId) return
        if (!SequenceStateMachine.isActive(latest.status) && latest.status != SequenceStatus.FAILED) return
        repository.saveRun(SequenceStateMachine.transition(latest, SequenceStatus.CANCELLED, message))
        gateway.closePanel()
        DebugLog.d("WordCard3Sequence", "cancelled run=$runId previous=${latest.status}")
    }

    private suspend fun <T> withTrackedPipeline(block: suspend () -> T): T {
        val job = currentCoroutineContext()[Job]
        activePipelineJob = job
        return try {
            block()
        } finally {
            if (activePipelineJob === job) activePipelineJob = null
        }
    }

    private suspend fun requireWaitingRun(): SequenceRun {
        val run = repository.currentRun.first()
            ?: throw IllegalStateException("진행 중인 단카3 작업이 없습니다.")
        require(run.status == SequenceStatus.WAITING_WORD_SELECTION) {
            "현재는 단어를 선택할 단계가 아닙니다. (${run.status})"
        }
        return run
    }

    private fun scheduleAutoSelection() {
        autoSelectionJob?.cancel()
        autoSelectionJob = scope.launch {
            delay(AUTO_SELECTION_WAIT_MS)
            val run = repository.currentRun.first()
            if (run?.status == SequenceStatus.WAITING_WORD_SELECTION && !run.userInteracted) {
                DebugLog.d("WordCard3Sequence", "auto selection timer fired run=${run.id}")
                runCatching { autoSelectNow() }
                    .onFailure { DebugLog.e("WordCard3Sequence", "auto selection timer failed", it) }
            }
        }
    }

    private companion object {
        const val AUTO_SELECTION_WAIT_MS = 30_000L
        const val AUTO_SELECTION_RATIO = 0.30
    }

    private data class RestartSpec(
        val captureMode: PromptCaptureMode,
        val stageOnePrompt: String,
        val stageTwoPrompt: String,
        val metadata: AnswerMetadata,
    )
}

private fun PromptCaptureMode.toCaptureSelectionMode(): CaptureSelectionMode = when (this) {
    PromptCaptureMode.REGION -> CaptureSelectionMode.REGION
    PromptCaptureMode.FULL_SCREEN -> CaptureSelectionMode.FULL_SCREEN
}
