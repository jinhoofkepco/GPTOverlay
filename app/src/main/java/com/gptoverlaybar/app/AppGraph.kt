package com.gptoverlaybar.app

import android.content.Context
import android.content.Intent
import com.gptoverlaybar.capture.CaptureController
import com.gptoverlaybar.capture.CaptureSelectionController
import com.gptoverlaybar.capture.CaptureSelectionMode
import com.gptoverlaybar.capture.MediaProjectionCaptureController
import com.gptoverlaybar.capture.OverlayCaptureSelectionController
import com.gptoverlaybar.data.DataStorePromptRepository
import com.gptoverlaybar.data.DataStorePromptExecutionRepository
import com.gptoverlaybar.data.AnswerRepository
import com.gptoverlaybar.data.DataStoreAnswerRepository
import com.gptoverlaybar.data.DataStoreSequenceRepository
import com.gptoverlaybar.data.BuiltInSequences
import com.gptoverlaybar.data.PromptRepository
import com.gptoverlaybar.data.PromptCaptureMode
import com.gptoverlaybar.data.PromptExecutionDefaults
import com.gptoverlaybar.data.PromptExecutionRepository
import com.gptoverlaybar.data.SequenceRepository
import com.gptoverlaybar.debug.DebugPanelActions
import com.gptoverlaybar.debug.DebugPanelDependencies
import com.gptoverlaybar.debug.DebugLog
import com.gptoverlaybar.gateway.GatewayController
import com.gptoverlaybar.gateway.OverlayPromptGateway
import com.gptoverlaybar.overlay.OverlayActionHandler
import com.gptoverlaybar.overlay.OverlayDependencies
import com.gptoverlaybar.overlay.OverlayPromptSelection
import kotlinx.coroutines.flow.first

object AppGraph {
    @Volatile
    private var initialized = false

    lateinit var promptRepository: PromptRepository
        private set
    lateinit var answerRepository: AnswerRepository
        private set
    lateinit var promptExecutionRepository: PromptExecutionRepository
        private set
    lateinit var sequenceRepository: SequenceRepository
        private set
    lateinit var captureController: CaptureController
        private set
    lateinit var captureSelectionController: CaptureSelectionController
        private set
    lateinit var gatewayController: GatewayController
        private set
    lateinit var sendCoordinator: SendCoordinator
        private set
    lateinit var wordCard3SequenceCoordinator: WordCard3SequenceCoordinator
        private set

    fun init(context: Context) {
        if (initialized) {
            return
        }
        synchronized(this) {
            if (initialized) {
                return
            }
            val appContext = context.applicationContext
            promptRepository = DataStorePromptRepository(appContext)
            answerRepository = DataStoreAnswerRepository(appContext)
            promptExecutionRepository = DataStorePromptExecutionRepository(appContext)
            sequenceRepository = DataStoreSequenceRepository(appContext)
            captureController = MediaProjectionCaptureController(appContext)
            captureSelectionController = OverlayCaptureSelectionController(appContext)
            gatewayController = OverlayPromptGateway(appContext)
            sendCoordinator = SendCoordinator(
                appContext,
                captureController,
                captureSelectionController,
                gatewayController,
                answerRepository,
            ) { AppOverlayVisibilityCoordinator.captureVisibility }
            wordCard3SequenceCoordinator = WordCard3SequenceCoordinator(
                sendCoordinator = sendCoordinator,
                gateway = gatewayController,
                repository = sequenceRepository,
                answerRepository = answerRepository,
                uiController = ActivitySequenceUiController(appContext),
            )
            OverlayDependencies.promptRepository = promptRepository
            OverlayDependencies.actionHandler = AppOverlayActionHandler
            DebugPanelDependencies.actions = AppDebugPanelActions
            initialized = true
            DebugLog.d("AppGraph", "initialized")
            wordCard3SequenceCoordinator.resumePending()
        }
    }

    fun ensure(context: Context) {
        if (!initialized) {
            init(context)
        }
    }
}

private object AppOverlayActionHandler : OverlayActionHandler {
    override fun openSettings(context: Context) {
        try {
            val intent = Intent(context, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            DebugLog.d("OverlayActions", "settings activity opened")
        } catch (tr: Throwable) {
            DebugLog.e("OverlayActions", "failed to open settings activity", tr)
        }
    }

    override fun openHistory(context: Context) {
        try {
            val intent = Intent(context, HistoryActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            DebugLog.d("OverlayActions", "history activity opened")
        } catch (tr: Throwable) {
            DebugLog.e("OverlayActions", "failed to open history activity", tr)
        }
    }

    override fun openGateway(context: Context) {
        try {
            AppGraph.gatewayController.openPanel()
            DebugLog.d("OverlayActions", "gateway panel opened from bar")
        } catch (tr: Throwable) {
            DebugLog.e("OverlayActions", "failed to open gateway panel", tr)
        }
    }

    override suspend fun sendPrompt(context: Context, selection: OverlayPromptSelection) {
        DebugLog.d(
            "OverlayActions",
            "send requested category=${selection.categoryId} item=${selection.itemId} promptChars=${selection.prompt.length}"
        )
        val config = AppGraph.promptExecutionRepository.configs.first()
            .firstOrNull { it.promptItemId == selection.itemId }
            ?: PromptExecutionDefaults.forItem(selection.itemId)
        DebugLog.d(
            "OverlayActions",
            "execution config item=${selection.itemId} mode=${config.captureMode} type=${config.executionType} stages=${config.stages.size}"
        )
        if (selection.itemId == BuiltInSequences.WORD_CARD_3_ITEM_ID) {
            AppGraph.wordCard3SequenceCoordinator.start(
                config,
                AnswerMetadata(
                    categoryId = selection.categoryId,
                    categoryName = selection.categoryName,
                    promptItemId = selection.itemId,
                    promptItemName = selection.itemName,
                ),
            )
        } else {
            if (AppGraph.wordCard3SequenceCoordinator.hasActiveRun()) {
                throw IllegalStateException("진행 중인 단카3 작업을 먼저 완료하거나 취소해 주세요.")
            }
            AppGraph.sendCoordinator.send(
                selection.prompt,
                config.captureMode.toCaptureSelectionMode(),
                AnswerMetadata(
                    categoryId = selection.categoryId,
                    categoryName = selection.categoryName,
                    promptItemId = selection.itemId,
                    promptItemName = selection.itemName,
                ),
            )
        }
    }
}

private fun PromptCaptureMode.toCaptureSelectionMode(): CaptureSelectionMode = when (this) {
    PromptCaptureMode.REGION -> CaptureSelectionMode.REGION
    PromptCaptureMode.FULL_SCREEN -> CaptureSelectionMode.FULL_SCREEN
}

private class ActivitySequenceUiController(
    private val context: Context,
) : SequenceUiController {
    override fun showSequence() {
        try {
            context.startActivity(
                Intent(context, SequenceActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            )
            DebugLog.d("SequenceUi", "sequence activity opened")
        } catch (tr: Throwable) {
            DebugLog.e("SequenceUi", "failed to open sequence activity", tr)
        }
    }
}

private object AppDebugPanelActions : DebugPanelActions {
    override fun loadLastCapturePreview() = AppGraph.sendCoordinator.loadLastCapturePreview()

    override fun checkGatewaySelectors() {
        DebugLog.d("DebugPanel", "gateway selector check requested")
        AppGraph.gatewayController.checkSelectors()
    }
}
