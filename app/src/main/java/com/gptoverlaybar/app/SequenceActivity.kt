package com.gptoverlaybar.app

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.gptoverlaybar.data.AnswerRecord
import com.gptoverlaybar.data.ComprehensionCheck
import com.gptoverlaybar.data.SequenceRun
import com.gptoverlaybar.data.SequenceStatus
import com.gptoverlaybar.data.WordCandidate
import com.gptoverlaybar.data.WordCard3Parser
import com.gptoverlaybar.data.WordCardResult
import com.gptoverlaybar.debug.DebugLog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class SequenceActivity : AppCompatActivity() {
    private lateinit var progress: LinearProgressIndicator
    private lateinit var statusTitle: TextView
    private lateinit var statusMessage: TextView
    private lateinit var errorText: TextView
    private lateinit var passageSection: View
    private lateinit var passageText: TextView
    private lateinit var candidateSection: View
    private lateinit var candidateSummary: TextView
    private lateinit var candidateContainer: LinearLayout
    private lateinit var selectAllButton: MaterialButton
    private lateinit var clearSelectionButton: MaterialButton
    private lateinit var resultSection: View
    private lateinit var cardContainer: LinearLayout
    private lateinit var checksTitle: TextView
    private lateinit var checksContainer: LinearLayout
    private lateinit var primaryButton: MaterialButton
    private lateinit var secondaryButton: MaterialButton
    private var currentRun: SequenceRun? = null
    private var selectedIds = mutableSetOf<String>()
    private var renderedRunId: String? = null
    private var historyMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.ensure(applicationContext)
        setContentView(R.layout.activity_sequence)
        bindViews()
        configureStaticActions()
        val answerId = intent.getStringExtra(EXTRA_ANSWER_ID)
        historyMode = !answerId.isNullOrBlank()
        if (historyMode) loadArchivedAnswer(requireNotNull(answerId)) else observeRun()
        DebugLog.d("SequenceActivity", "onCreate historyMode=$historyMode answer=${answerId.orEmpty()}")
    }

    override fun onStart() {
        super.onStart()
        AppOverlayVisibilityCoordinator.suppress(this, "sequence")
    }

    override fun onStop() {
        AppOverlayVisibilityCoordinator.release(this, "sequence")
        super.onStop()
    }

    private fun bindViews() {
        progress = findViewById(R.id.sequenceProgress)
        statusTitle = findViewById(R.id.sequenceStatusTitle)
        statusMessage = findViewById(R.id.sequenceStatusMessage)
        errorText = findViewById(R.id.sequenceError)
        passageSection = findViewById(R.id.passageSection)
        passageText = findViewById(R.id.passageText)
        candidateSection = findViewById(R.id.candidateSection)
        candidateSummary = findViewById(R.id.candidateSummary)
        candidateContainer = findViewById(R.id.candidateContainer)
        selectAllButton = findViewById(R.id.selectAllButton)
        clearSelectionButton = findViewById(R.id.clearSelectionButton)
        resultSection = findViewById(R.id.resultSection)
        cardContainer = findViewById(R.id.cardContainer)
        checksTitle = findViewById(R.id.checksTitle)
        checksContainer = findViewById(R.id.checksContainer)
        primaryButton = findViewById(R.id.sequencePrimaryButton)
        secondaryButton = findViewById(R.id.sequenceSecondaryButton)
        findViewById<ImageButton>(R.id.sequenceCloseButton).setOnClickListener { handleClose() }
    }

    private fun configureStaticActions() {
        selectAllButton.setOnClickListener {
            val run = currentRun ?: return@setOnClickListener
            selectedIds = run.candidates.mapTo(mutableSetOf()) { it.id }
            persistDraftSelection()
        }
        clearSelectionButton.setOnClickListener {
            selectedIds.clear()
            persistDraftSelection()
        }
    }

    private fun observeRun() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AppGraph.sequenceRepository.currentRun.collect { run ->
                    if (run == null) {
                        DebugLog.e("SequenceActivity", "current run is empty")
                        finish()
                    } else {
                        render(run)
                    }
                }
            }
        }
    }

    private fun loadArchivedAnswer(answerId: String) {
        lifecycleScope.launch {
            val answer = AppGraph.answerRepository.answers.first()
                .firstOrNull { it.id == answerId }
            if (answer == null) {
                DebugLog.e("SequenceActivity", "archived answer missing id=$answerId")
                Toast.makeText(this@SequenceActivity, "저장된 단카3 결과를 찾지 못했습니다.", Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }
            val run = archivedRun(answer)
            render(run)
            DebugLog.d(
                "SequenceActivity",
                "archived result rendered answer=$answerId cards=${run.cards.size} snapshot=${answer.wordCard3Result != null}"
            )
        }
    }

    private fun archivedRun(answer: AnswerRecord): SequenceRun {
        val snapshot = answer.wordCard3Result
        val legacyCards = if (snapshot == null) {
            runCatching { WordCard3Parser().parseCards(answer.response) }
                .onFailure { DebugLog.e("SequenceActivity", "legacy answer parse failed id=${answer.id}", it) }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
        return SequenceRun(
            id = "history-${answer.id}",
            status = SequenceStatus.COMPLETED,
            message = "저장된 단카3 최종 결과입니다.",
            categoryId = answer.categoryId,
            categoryName = answer.categoryName,
            promptItemId = answer.promptItemId,
            promptItemName = answer.promptItemName,
            capturePath = answer.capturePath,
            pages = snapshot?.pages.orEmpty(),
            passage = snapshot?.passage.orEmpty(),
            candidates = snapshot?.candidates.orEmpty(),
            cards = snapshot?.cards ?: legacyCards,
            checks = snapshot?.checks.orEmpty(),
            rawCardsResponse = answer.response,
            createdAtEpochMs = answer.createdAtEpochMs,
            updatedAtEpochMs = answer.createdAtEpochMs,
        )
    }

    private fun render(run: SequenceRun) {
        currentRun = run
        if (renderedRunId != run.id) {
            renderedRunId = run.id
            selectedIds = run.candidates.filter { it.selected }.mapTo(mutableSetOf()) { it.id }
        } else if (run.status == SequenceStatus.WAITING_WORD_SELECTION) {
            selectedIds = run.candidates.filter { it.selected }.mapTo(mutableSetOf()) { it.id }
        }
        statusTitle.text = statusLabel(run.status)
        statusMessage.text = run.message
        progress.visibility = if (run.status in runningStatuses) View.VISIBLE else View.INVISIBLE
        errorText.visibility = if (run.error.isNullOrBlank()) View.GONE else View.VISIBLE
        errorText.text = run.error.orEmpty()

        passageSection.visibility = if (run.passage.isBlank()) View.GONE else View.VISIBLE
        passageText.text = run.pages.joinToString("\n\n") { page -> page.lines.joinToString("\n") }

        val showCandidates = run.status == SequenceStatus.WAITING_WORD_SELECTION
        candidateSection.visibility = if (showCandidates) View.VISIBLE else View.GONE
        if (showCandidates) renderCandidates(run.candidates)

        resultSection.visibility = if (run.cards.isEmpty()) View.GONE else View.VISIBLE
        if (run.cards.isNotEmpty()) renderResults(run)
        configureActions(run)
        DebugLog.d(
            "SequenceActivity",
            "render run=${run.id} status=${run.status} selected=${selectedIds.size} cards=${run.cards.size}"
        )
    }

    private fun renderCandidates(candidates: List<WordCandidate>) {
        candidateSummary.text = getString(
            R.string.candidate_selection_count,
            selectedIds.size,
            candidates.size,
        )
        candidateContainer.removeAllViews()
        candidates.forEach { candidate -> candidateContainer.addView(candidateRow(candidate)) }
        primaryButton.isEnabled = selectedIds.isNotEmpty()
    }

    private fun candidateRow(candidate: WordCandidate): View {
        val selected = candidate.id in selectedIds
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(10), dp(7), dp(12), dp(9))
            isActivated = selected
            background = ContextCompat.getDrawable(this@SequenceActivity, R.drawable.bg_candidate_row)
        }
        val check = CheckBox(this).apply {
            text = candidate.word
            isChecked = selected
            isClickable = false
            setTextColor(ContextCompat.getColor(this@SequenceActivity, R.color.text_primary))
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(check, LinearLayout.LayoutParams.MATCH_PARENT, dp(40))
        if (candidate.sourceSentence.isNotBlank()) {
            row.addView(TextView(this).apply {
                text = candidate.sourceSentence
                setTextColor(ContextCompat.getColor(this@SequenceActivity, R.color.text_secondary))
                textSize = 13f
                setPadding(dp(40), 0, dp(4), dp(2))
            })
        }
        row.setOnClickListener {
            if (candidate.id in selectedIds) selectedIds.remove(candidate.id) else selectedIds.add(candidate.id)
            persistDraftSelection()
        }
        return row.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }
    }

    private fun persistDraftSelection() {
        val snapshot = selectedIds.toSet()
        renderCandidates(currentRun?.candidates.orEmpty())
        lifecycleScope.launch {
            runCatching { AppGraph.wordCard3SequenceCoordinator.updateDraftSelection(snapshot) }
                .onFailure { showError("선택 저장 실패", it) }
        }
    }

    private fun renderResults(run: SequenceRun) {
        cardContainer.removeAllViews()
        run.cards.forEachIndexed { index, card -> cardContainer.addView(resultCard(index, card)) }
        checksTitle.visibility = if (run.checks.isEmpty()) View.GONE else View.VISIBLE
        checksContainer.removeAllViews()
        run.checks.forEachIndexed { index, check -> checksContainer.addView(checkView(index, check)) }
    }

    private fun resultCard(index: Int, card: WordCardResult): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(16))
            background = ContextCompat.getDrawable(this@SequenceActivity, R.drawable.bg_sequence_card)
        }
        root.addView(bodyText("${index + 1}. ${card.word}", 19f, R.color.accent, bold = true))
        root.addView(sectionLabel("뜻"))
        root.addView(bodyText(card.meaningKo.joinToString("\n") { "- $it" }, 15f, R.color.text_primary))
        root.addView(sectionLabel("문장 구조"))
        root.addView(bodyText(card.structureKo.joinToString("\n") { "- $it" }, 15f, R.color.text_primary))
        if (card.examples.isNotEmpty()) {
            root.addView(sectionLabel("예문"))
            root.addView(
                bodyText(
                    card.examples.joinToString("\n\n") { example ->
                        buildString {
                            append(example.en)
                            if (example.ko.isNotBlank()) append("\n").append(example.ko)
                            if (example.noteKo.isNotBlank()) append("\n").append(example.noteKo)
                        }
                    },
                    14f,
                    R.color.text_primary,
                )
            )
        }
        return root.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
    }

    private fun checkView(index: Int, check: ComprehensionCheck): View {
        val choices = check.choices.joinToString("\n") { "- $it" }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(8), dp(2), dp(14))
            addView(bodyText("${index + 1}. ${check.question}", 15f, R.color.text_primary, bold = true))
            addView(bodyText(choices, 14f, R.color.text_secondary))
            addView(bodyText("정답: ${check.answer}", 14f, R.color.accent))
        }
    }

    private fun sectionLabel(label: String): TextView = bodyText(
        label,
        12f,
        R.color.text_secondary,
        bold = true,
    ).apply { setPadding(0, dp(15), 0, dp(5)) }

    private fun bodyText(
        value: String,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
    ) = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(ContextCompat.getColor(this@SequenceActivity, color))
        setLineSpacing(0f, 1.18f)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextIsSelectable(true)
    }

    private fun configureActions(run: SequenceRun) {
        primaryButton.isEnabled = true
        secondaryButton.isEnabled = true
        if (historyMode) {
            secondaryButton.visibility = View.GONE
            primaryButton.visibility = View.VISIBLE
            primaryButton.text = "닫기"
            primaryButton.setOnClickListener { finish() }
            return
        }
        when (run.status) {
            SequenceStatus.WAITING_WORD_SELECTION -> {
                secondaryButton.visibility = View.VISIBLE
                secondaryButton.text = "자동 선택"
                secondaryButton.setOnClickListener { runOperation { autoSelectNow() } }
                primaryButton.visibility = View.VISIBLE
                primaryButton.text = "선택한 단어 보내기"
                primaryButton.isEnabled = selectedIds.isNotEmpty()
                primaryButton.setOnClickListener {
                    val selection = selectedIds.toSet()
                    runOperation { submitSelection(selection) }
                }
            }
            SequenceStatus.FAILED -> {
                secondaryButton.visibility = View.VISIBLE
                secondaryButton.text = "작업 취소"
                secondaryButton.setOnClickListener { runOperation { cancelCurrent() } }
                primaryButton.visibility = View.VISIBLE
                primaryButton.text = "다시 시도"
                primaryButton.setOnClickListener { runOperation { retryCurrent() } }
            }
            SequenceStatus.COMPLETED, SequenceStatus.CANCELLED -> {
                secondaryButton.visibility = View.GONE
                primaryButton.visibility = View.VISIBLE
                primaryButton.text = "닫기"
                primaryButton.setOnClickListener { finish() }
            }
            SequenceStatus.CAPTURING,
            SequenceStatus.EXTRACTING,
            SequenceStatus.AUTO_SELECTING,
            SequenceStatus.GENERATING_CARDS,
            SequenceStatus.GENERATING_CHECKS -> {
                secondaryButton.visibility = View.VISIBLE
                secondaryButton.text = "작업 취소"
                secondaryButton.setOnClickListener { cancelAndFinish() }
                primaryButton.visibility = View.VISIBLE
                primaryButton.text = "백그라운드로"
                primaryButton.setOnClickListener { finish() }
            }
        }
    }

    private fun runOperation(
        onSuccess: (() -> Unit)? = null,
        operation: suspend WordCard3SequenceCoordinator.() -> Unit,
    ) {
        primaryButton.isEnabled = false
        secondaryButton.isEnabled = false
        AppGraph.wordCard3SequenceCoordinator.launchOperation {
            val result = runCatching { operation() }
            if (isDestroyed || isFinishing) {
                DebugLog.d("SequenceActivity", "operation completed after screen closed failure=${result.isFailure}")
                return@launchOperation
            }
            result
                .onSuccess { onSuccess?.invoke() }
                .onFailure { showError("단카3 처리 실패", it) }
        }
    }

    private fun handleClose() {
        if (historyMode) {
            finish()
            return
        }
        val run = currentRun
        if (run == null || !com.gptoverlaybar.data.SequenceStateMachine.isActive(run.status)) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("단카3 작업을 닫을까요?")
            .setMessage("작업을 취소하거나, 백그라운드에서 계속하게 둘 수 있습니다.")
            .setPositiveButton("작업 취소") { _, _ -> cancelAndFinish() }
            .setNeutralButton("백그라운드로") { _, _ -> finish() }
            .setNegativeButton("계속 진행", null)
            .show()
    }

    private fun cancelAndFinish() {
        runOperation(onSuccess = { finish() }) { cancelCurrent() }
    }

    private fun showError(prefix: String, tr: Throwable) {
        DebugLog.e("SequenceActivity", prefix, tr)
        Toast.makeText(this, tr.message ?: prefix, Toast.LENGTH_LONG).show()
        primaryButton.isEnabled = true
        secondaryButton.isEnabled = true
    }

    private fun statusLabel(status: SequenceStatus): String = when (status) {
        SequenceStatus.CAPTURING -> "화면 캡처"
        SequenceStatus.EXTRACTING -> "지문 분석"
        SequenceStatus.WAITING_WORD_SELECTION -> "단어 선택"
        SequenceStatus.AUTO_SELECTING -> "자동 선택"
        SequenceStatus.GENERATING_CARDS -> "설명 생성"
        SequenceStatus.GENERATING_CHECKS -> "이해 문제 생성"
        SequenceStatus.COMPLETED -> "완료"
        SequenceStatus.FAILED -> "처리 실패"
        SequenceStatus.CANCELLED -> "취소됨"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_ANSWER_ID = "answer_id"

        val runningStatuses = setOf(
            SequenceStatus.CAPTURING,
            SequenceStatus.EXTRACTING,
            SequenceStatus.AUTO_SELECTING,
            SequenceStatus.GENERATING_CARDS,
            SequenceStatus.GENERATING_CHECKS,
        )
    }
}
