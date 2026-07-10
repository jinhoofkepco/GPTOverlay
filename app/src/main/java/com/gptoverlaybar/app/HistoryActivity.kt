package com.gptoverlaybar.app

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.gptoverlaybar.data.AnswerRecord
import com.gptoverlaybar.data.AnswerType
import com.gptoverlaybar.debug.DebugLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

class HistoryActivity : AppCompatActivity() {
    private lateinit var subtitle: TextView
    private lateinit var clearButton: MaterialButton
    private lateinit var listContainer: LinearLayout
    private var answers: List<AnswerRecord> = emptyList()
    private val dateFormat = SimpleDateFormat("MM.dd HH:mm", Locale.KOREA)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.ensure(this)
        setContentView(R.layout.activity_history)
        subtitle = findViewById(R.id.historySubtitle)
        clearButton = findViewById(R.id.clearHistoryButton)
        listContainer = findViewById(R.id.historyListContainer)
        findViewById<ImageButton>(R.id.closeHistoryButton).setOnClickListener { finish() }
        clearButton.setOnClickListener { confirmClear() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AppGraph.answerRepository.answers.collect { next ->
                    answers = next
                    render()
                }
            }
        }
        DebugLog.d("HistoryActivity", "onCreate")
    }

    override fun onStart() {
        super.onStart()
        AppOverlayVisibilityCoordinator.suppress(this, "history")
        DebugLog.d("HistoryActivity", "onStart; overlay hidden")
    }

    override fun onStop() {
        AppOverlayVisibilityCoordinator.release(this, "history")
        DebugLog.d("HistoryActivity", "onStop; overlay restored")
        super.onStop()
    }

    private fun render() {
        subtitle.text = getString(R.string.count_format, answers.size)
        clearButton.isEnabled = answers.isNotEmpty()
        listContainer.removeAllViews()
        if (answers.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "저장된 답변이 없습니다."
                textSize = 15f
                gravity = android.view.Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setPadding(0, dp(48), 0, dp(48))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            })
            return
        }
        answers.forEach { answer -> listContainer.addView(answerRow(answer)) }
        DebugLog.d("HistoryActivity", "render answers=${answers.size}")
    }

    private fun answerRow(answer: AnswerRecord): View {
        val row = LayoutInflater.from(this).inflate(R.layout.item_answer, listContainer, false)
        row.findViewById<TextView>(R.id.answerTitle).text = answer.promptItemName
        row.findViewById<TextView>(R.id.answerMeta).text = getString(
            R.string.answer_meta_format,
            answer.categoryName,
            dateFormat.format(Date(answer.createdAtEpochMs)),
        )
        row.findViewById<TextView>(R.id.answerPreview).text =
            if (answer.type == AnswerType.WORD_CARD_3) {
                val count = answer.wordCard3Result?.cards?.size
                if (count != null) "단어 카드 ${count}개 · 최종 결과 보기" else "단카3 최종 결과 보기"
            } else {
                answer.response
            }
        row.setOnClickListener { openAnswer(answer) }
        row.findViewById<ImageButton>(R.id.answerMenuButton).setOnClickListener { anchor ->
            PopupMenu(this, anchor).apply {
                menu.add(0, MENU_OPEN, 0, "보기")
                menu.add(0, MENU_DELETE, 1, "삭제")
                setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        MENU_OPEN -> {
                            openAnswer(answer)
                            true
                        }
                        MENU_DELETE -> {
                            confirmDelete(answer)
                            true
                        }
                        else -> false
                    }
                }
                show()
            }
        }
        return row
    }

    private fun openAnswer(answer: AnswerRecord) {
        if (answer.type == AnswerType.WORD_CARD_3) {
            startActivity(
                Intent(this, SequenceActivity::class.java)
                    .putExtra(SequenceActivity.EXTRA_ANSWER_ID, answer.id)
            )
            DebugLog.d("HistoryActivity", "word card result opened answer=${answer.id}")
        } else {
            showDetail(answer)
        }
    }

    private fun showDetail(answer: AnswerRecord) {
        val content = layoutInflater.inflate(R.layout.dialog_answer_detail, null)
        content.findViewById<TextView>(R.id.detailPromptText).text = answer.prompt
        content.findViewById<TextView>(R.id.detailResponseText).text = answer.response
        MaterialAlertDialogBuilder(this)
            .setTitle(answer.promptItemName)
            .setView(content)
            .setNegativeButton("삭제") { _, _ -> delete(answer.id) }
            .setPositiveButton("닫기", null)
            .show()
        DebugLog.d("HistoryActivity", "detail opened answer=${answer.id}")
    }

    private fun confirmDelete(answer: AnswerRecord) {
        MaterialAlertDialogBuilder(this)
            .setTitle("'${answer.promptItemName}' 답변 삭제")
            .setMessage("이 답변 기록을 삭제할까요?")
            .setNegativeButton("취소", null)
            .setPositiveButton("삭제") { _, _ -> delete(answer.id) }
            .show()
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle("답변 기록 전체 삭제")
            .setMessage("저장된 답변 ${answers.size}개를 모두 삭제할까요?")
            .setNegativeButton("취소", null)
            .setPositiveButton("전체 삭제") { _, _ ->
                lifecycleScope.launch {
                    runCatching { AppGraph.answerRepository.clear() }
                        .onFailure { showError("답변 기록 삭제 실패", it) }
                }
            }
            .show()
    }

    private fun delete(id: String) {
        lifecycleScope.launch {
            runCatching { AppGraph.answerRepository.delete(id) }
                .onFailure { showError("답변 삭제 실패", it) }
        }
    }

    private fun showError(message: String, tr: Throwable) {
        DebugLog.e("HistoryActivity", message, tr)
        Toast.makeText(this, tr.message ?: message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val MENU_OPEN = 1
        const val MENU_DELETE = 2
    }
}
