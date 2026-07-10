package com.gptoverlaybar.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.gptoverlaybar.data.BuiltInSequences
import com.gptoverlaybar.data.PromptCaptureMode
import com.gptoverlaybar.data.PromptCategory
import com.gptoverlaybar.data.PromptExecutionConfig
import com.gptoverlaybar.data.PromptExecutionDefaults
import com.gptoverlaybar.data.PromptExecutionRepository
import com.gptoverlaybar.data.PromptExecutionType
import com.gptoverlaybar.data.PromptItem
import com.gptoverlaybar.data.PromptRepository
import com.gptoverlaybar.data.PromptStageConfig
import com.gptoverlaybar.data.WordCard3Prompts
import com.gptoverlaybar.debug.DebugLog
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var speechTarget: TextInputEditText? = null
    private var speechInsertAt: Int = 0
    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            DebugLog.d("SettingsVoice", "voice input cancelled result=${result.resultCode}")
            return@registerForActivityResult
        }
        val spoken = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.trim()
            .orEmpty()
        val target = speechTarget
        if (target == null || spoken.isBlank()) {
            DebugLog.e("SettingsVoice", "voice result or target is empty")
            return@registerForActivityResult
        }
        val editable = target.text ?: return@registerForActivityResult
        val insertAt = speechInsertAt.coerceIn(0, editable.length)
        editable.insert(insertAt, spoken)
        target.setSelection((insertAt + spoken.length).coerceAtMost(editable.length))
        DebugLog.d("SettingsVoice", "voice inserted chars=${spoken.length} position=$insertAt")
    }
    private lateinit var repository: PromptRepository
    private lateinit var executionRepository: PromptExecutionRepository
    private lateinit var titleText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var backButton: ImageButton
    private lateinit var closeButton: ImageButton
    private lateinit var addButton: MaterialButton
    private lateinit var listContainer: LinearLayout

    private var categories: List<PromptCategory> = emptyList()
    private var executionConfigs: List<PromptExecutionConfig> = emptyList()
    private var selectedCategoryId: String? = null
    private var screen: Screen = Screen.Categories

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.ensure(this)
        repository = AppGraph.promptRepository
        executionRepository = AppGraph.promptExecutionRepository
        DebugLog.d("SettingsActivity", "onCreate")
        setContentView(R.layout.activity_settings)

        titleText = findViewById(R.id.settingsTitleText)
        subtitleText = findViewById(R.id.settingsSubtitleText)
        backButton = findViewById(R.id.backButton)
        closeButton = findViewById(R.id.closeButton)
        addButton = findViewById(R.id.addButton)
        listContainer = findViewById(R.id.listContainer)

        backButton.setOnClickListener { showCategoryScreen() }
        closeButton.setOnClickListener {
            DebugLog.d("SettingsActivity", "close")
            finish()
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (screen == Screen.Items) {
                    showCategoryScreen()
                } else {
                    finish()
                }
            }
        })

        scope.launch {
            repository.categories.collectLatest { nextCategories ->
                categories = nextCategories
                if (screen == Screen.Items && selectedCategory() == null) {
                    DebugLog.d(
                        "SettingsActivity",
                        "selected category removed; returning to category list"
                    )
                    screen = Screen.Categories
                    selectedCategoryId = null
                }
                render()
            }
        }
        scope.launch {
            executionRepository.configs.collectLatest { nextConfigs ->
                executionConfigs = nextConfigs
                DebugLog.d("SettingsActivity", "execution configs updated count=${nextConfigs.size}")
                render()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppOverlayVisibilityCoordinator.suppress(this, "settings")
        DebugLog.d("SettingsActivity", "onStart; overlay hidden")
    }

    override fun onStop() {
        AppOverlayVisibilityCoordinator.release(this, "settings")
        DebugLog.d("SettingsActivity", "onStop; overlay restored")
        super.onStop()
    }

    override fun onDestroy() {
        DebugLog.d("SettingsActivity", "onDestroy")
        scope.cancel()
        super.onDestroy()
    }

    private fun showCategoryScreen() {
        DebugLog.d("SettingsActivity", "back to categories")
        screen = Screen.Categories
        selectedCategoryId = null
        render()
    }

    private fun render() {
        when (screen) {
            Screen.Categories -> renderCategories()
            Screen.Items -> renderItems()
        }
    }

    private fun renderCategories() {
        titleText.setText(R.string.categories)
        subtitleText.text = getString(R.string.count_format, categories.size)
        backButton.visibility = View.INVISIBLE
        addButton.setText(R.string.add_category)
        addButton.setOnClickListener {
            DebugLog.d("SettingsActivity", "add category clicked")
            showCategoryDialog(null)
        }
        listContainer.removeAllViews()

        categories.forEach { category ->
            listContainer.addView(categoryRow(category))
        }
        if (categories.isEmpty()) {
            listContainer.addView(emptyText("카테고리가 없습니다."))
        }
    }

    private fun renderItems() {
        val category = selectedCategory()
        if (category == null) {
            showCategoryScreen()
            return
        }

        titleText.text = category.name
        subtitleText.text = getString(R.string.prompt_count_format, category.items.size)
        backButton.visibility = View.VISIBLE
        addButton.setText(R.string.add_prompt)
        addButton.setOnClickListener {
            DebugLog.d("SettingsActivity", "add item clicked category=${category.id}")
            showItemDialog(category, null)
        }
        listContainer.removeAllViews()

        category.items.forEach { item ->
            listContainer.addView(itemRow(category, item))
        }
        if (category.items.isEmpty()) {
            listContainer.addView(emptyText("프롬프트가 없습니다."))
        }
    }

    private fun categoryRow(category: PromptCategory): View {
        val row = LayoutInflater.from(this).inflate(R.layout.item_category, listContainer, false)
        row.findViewById<TextView>(R.id.categoryNameText).text = category.name
        row.findViewById<TextView>(R.id.categoryCountText).text =
            getString(R.string.prompt_count_format, category.items.size)
        row.setOnClickListener { openCategory(category) }
        row.findViewById<ImageButton>(R.id.categoryMenuButton).setOnClickListener { anchor ->
            showCategoryMenu(anchor, category)
        }
        return row
    }

    private fun itemRow(category: PromptCategory, item: PromptItem): View {
        val row = LayoutInflater.from(this).inflate(R.layout.item_prompt, listContainer, false)
        row.findViewById<TextView>(R.id.promptNameText).text = item.name
        val config = executionConfig(item.id)
        val mode = if (config.captureMode == PromptCaptureMode.REGION) "영역 지정" else "전체 화면"
        row.findViewById<TextView>(R.id.promptBodyText).text =
            if (config.executionType == PromptExecutionType.WORD_CARD_3) {
                "$mode · 2단계 프롬프트"
            } else {
                "$mode · ${item.prompt}"
            }
        row.setOnClickListener {
            DebugLog.d("SettingsActivity", "edit item row ${item.id}")
            showItemDialog(category, item)
        }
        row.findViewById<ImageButton>(R.id.promptMenuButton).setOnClickListener { anchor ->
            showItemMenu(anchor, category, item)
        }
        return row
    }

    private fun showCategoryMenu(anchor: View, category: PromptCategory) {
        PopupMenu(this, anchor).apply {
            menu.add(0, MENU_EDIT, 0, "이름 수정")
            menu.add(0, MENU_DELETE, 1, "삭제")
            setOnMenuItemClickListener { menuItem ->
                when (menuItem.itemId) {
                    MENU_EDIT -> {
                        DebugLog.d("SettingsActivity", "edit category ${category.id}")
                        showCategoryDialog(category)
                        true
                    }
                    MENU_DELETE -> {
                        confirmDelete(
                            "'${category.name}' 삭제",
                            "포함된 프롬프트도 함께 삭제됩니다."
                        ) {
                            launchLogged("delete category ${category.id}") {
                                category.items.forEach { executionRepository.delete(it.id) }
                                repository.deleteCategory(category.id)
                            }
                        }
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    private fun showItemMenu(anchor: View, category: PromptCategory, item: PromptItem) {
        PopupMenu(this, anchor).apply {
            menu.add(0, MENU_EDIT, 0, "수정")
            menu.add(0, MENU_DELETE, 1, "삭제")
            setOnMenuItemClickListener { menuItem ->
                when (menuItem.itemId) {
                    MENU_EDIT -> {
                        showItemDialog(category, item)
                        true
                    }
                    MENU_DELETE -> {
                        confirmDelete("'${item.name}' 삭제", "이 프롬프트를 삭제할까요?") {
                            launchLogged("delete item ${item.id}") {
                                executionRepository.delete(item.id)
                                repository.deleteItem(category.id, item.id)
                            }
                        }
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    private fun openCategory(category: PromptCategory) {
        DebugLog.d("SettingsActivity", "open category ${category.id}")
        selectedCategoryId = category.id
        screen = Screen.Items
        render()
    }

    private fun showCategoryDialog(category: PromptCategory?) {
        val content = layoutInflater.inflate(R.layout.dialog_category, null)
        val input = content.findViewById<TextInputEditText>(R.id.categoryNameInput)
        input.setText(category?.name.orEmpty())
        input.setSelection(input.text?.length ?: 0)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (category == null) "카테고리 추가" else "카테고리 이름 수정")
            .setView(content)
            .setNegativeButton("취소", null)
            .setPositiveButton("저장", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isBlank()) {
                    input.error = "이름을 입력하세요."
                    DebugLog.e("SettingsActivity", "category name is blank")
                    return@setOnClickListener
                }
                val next = category?.copy(name = name)
                    ?: PromptCategory(id = newId("category"), name = name, items = emptyList())
                launchLogged("upsert category ${next.id}") {
                    repository.upsertCategory(next)
                }
                dialog.dismiss()
            }
        }
        dialog.show()
        input.requestFocus()
    }

    private fun showItemDialog(category: PromptCategory, item: PromptItem?) {
        val content = layoutInflater.inflate(R.layout.dialog_prompt, null)
        val nameInput = content.findViewById<TextInputEditText>(R.id.promptNameInput)
        val captureToggle = content.findViewById<MaterialButtonToggleGroup>(R.id.captureModeToggle)
        val singlePromptLayout = content.findViewById<TextInputLayout>(R.id.singlePromptLayout)
        val sequencePromptLayouts = content.findViewById<LinearLayout>(R.id.sequencePromptLayouts)
        val promptInput = content.findViewById<TextInputEditText>(R.id.promptBodyInput)
        val stageOneInput = content.findViewById<TextInputEditText>(R.id.stageOnePromptInput)
        val stageTwoInput = content.findViewById<TextInputEditText>(R.id.stageTwoPromptInput)
        val itemId = item?.id ?: newId("item")
        val isWordCard3 = itemId == BuiltInSequences.WORD_CARD_3_ITEM_ID
        val config = executionConfig(itemId)
        nameInput.setText(item?.name.orEmpty())
        promptInput.setText(item?.prompt.orEmpty())
        captureToggle.check(
            if (config.captureMode == PromptCaptureMode.REGION) {
                R.id.captureRegionButton
            } else {
                R.id.captureFullButton
            }
        )
        singlePromptLayout.visibility = if (isWordCard3) View.GONE else View.VISIBLE
        sequencePromptLayouts.visibility = if (isWordCard3) View.VISIBLE else View.GONE
        if (isWordCard3) {
            stageOneInput.setText(
                config.stage(WordCard3Prompts.STAGE_EXTRACT)?.prompt
                    ?: WordCard3Prompts.defaultStageOnePrompt
            )
            stageTwoInput.setText(
                config.stage(WordCard3Prompts.STAGE_CARDS)?.prompt
                    ?: WordCard3Prompts.defaultStageTwoPrompt
            )
        }
        enableVoiceInput(promptInput)
        enableVoiceInput(stageOneInput)
        enableVoiceInput(stageTwoInput)

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (item == null) "프롬프트 추가" else "프롬프트 수정")
            .setView(content)
            .setNegativeButton("취소", null)
            .setPositiveButton("저장", null)
            .create()
        dialog.setOnShowListener {
            dialog.window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            DebugLog.d("SettingsActivity", "prompt dialog expanded to full screen width")
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val name = nameInput.text?.toString()?.trim().orEmpty()
                val prompt = promptInput.text?.toString()?.trim().orEmpty()
                val stageOne = stageOneInput.text?.toString()?.trim().orEmpty()
                val stageTwo = stageTwoInput.text?.toString()?.trim().orEmpty()
                var valid = true
                if (name.isBlank()) {
                    nameInput.error = "이름을 입력하세요."
                    valid = false
                }
                if (!isWordCard3 && prompt.isBlank()) {
                    promptInput.error = "프롬프트를 입력하세요."
                    valid = false
                }
                if (isWordCard3 && stageOne.isBlank()) {
                    stageOneInput.error = "1단계 프롬프트를 입력하세요."
                    valid = false
                }
                if (isWordCard3 && stageTwo.isBlank()) {
                    stageTwoInput.error = "2단계 프롬프트를 입력하세요."
                    valid = false
                } else if (
                    isWordCard3 &&
                    (WordCard3Prompts.PASSAGE_PLACEHOLDER !in stageTwo ||
                        WordCard3Prompts.SELECTED_WORDS_PLACEHOLDER !in stageTwo)
                ) {
                    stageTwoInput.error = "{{passage}}와 {{selected_words_json}}가 필요합니다."
                    valid = false
                }
                if (!valid) {
                    DebugLog.e("SettingsActivity", "item or execution prompt validation failed item=$itemId")
                    return@setOnClickListener
                }
                val storedPrompt = if (isWordCard3) stageOne else prompt
                val next = item?.copy(name = name, prompt = storedPrompt)
                    ?: PromptItem(id = itemId, name = name, prompt = storedPrompt)
                val captureMode = if (captureToggle.checkedButtonId == R.id.captureFullButton) {
                    PromptCaptureMode.FULL_SCREEN
                } else {
                    PromptCaptureMode.REGION
                }
                val nextConfig = if (isWordCard3) {
                    PromptExecutionConfig(
                        promptItemId = itemId,
                        captureMode = captureMode,
                        executionType = PromptExecutionType.WORD_CARD_3,
                        stages = listOf(
                            PromptStageConfig(
                                id = WordCard3Prompts.STAGE_EXTRACT,
                                name = "1단계 - 지문과 단어 후보",
                                prompt = stageOne,
                            ),
                            PromptStageConfig(
                                id = WordCard3Prompts.STAGE_CARDS,
                                name = "2단계 - 단어와 문장 설명",
                                prompt = stageTwo,
                            ),
                        ),
                    )
                } else {
                    PromptExecutionConfig(
                        promptItemId = itemId,
                        captureMode = captureMode,
                        executionType = PromptExecutionType.SINGLE,
                    )
                }
                launchLogged("upsert item ${next.id}") {
                    repository.upsertItem(category.id, next)
                    executionRepository.upsert(nextConfig)
                }
                dialog.dismiss()
            }
        }
        dialog.show()
        nameInput.requestFocus()
    }

    private fun confirmDelete(title: String, message: String, onConfirm: () -> Unit) {
        DebugLog.d("SettingsActivity", "confirm delete: $title")
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("취소", null)
            .setPositiveButton("삭제") { _, _ -> onConfirm() }
            .show()
    }

    private fun enableVoiceInput(input: TextInputEditText) {
        input.setOnLongClickListener {
            speechTarget = input
            speechInsertAt = input.selectionStart
                .takeIf { it >= 0 }
                ?.coerceAtMost(input.text?.length ?: 0)
                ?: (input.text?.length ?: 0)
            PopupMenu(this, input).apply {
                menu.add(0, MENU_VOICE_INPUT, 0, getString(R.string.voice_input))
                setOnMenuItemClickListener { item ->
                    if (item.itemId == MENU_VOICE_INPUT) {
                        launchVoiceInput()
                        true
                    } else {
                        false
                    }
                }
                show()
            }
            DebugLog.d("SettingsVoice", "voice popup shown position=$speechInsertAt")
            true
        }
    }

    private fun launchVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_input))
        }
        try {
            speechLauncher.launch(intent)
            DebugLog.d("SettingsVoice", "Korean voice recognizer launched")
        } catch (tr: ActivityNotFoundException) {
            DebugLog.e("SettingsVoice", "voice recognizer is unavailable", tr)
            android.widget.Toast.makeText(
                this,
                "이 기기에서 음성 입력을 사용할 수 없습니다.",
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun selectedCategory(): PromptCategory? {
        return categories.firstOrNull { it.id == selectedCategoryId }
    }

    private fun executionConfig(itemId: String): PromptExecutionConfig =
        executionConfigs.firstOrNull { it.promptItemId == itemId }
            ?: PromptExecutionDefaults.forItem(itemId)

    private fun launchLogged(description: String, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                DebugLog.d("SettingsActivity", description)
            } catch (tr: Throwable) {
                DebugLog.e("SettingsActivity", "failed to $description", tr)
            }
        }
    }

    private fun emptyText(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 15f
            gravity = android.view.Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(40), 0, dp(40))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun newId(prefix: String): String = "$prefix-${UUID.randomUUID()}"

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private enum class Screen { Categories, Items }

    private companion object {
        const val MENU_EDIT = 1
        const val MENU_DELETE = 2
        const val MENU_VOICE_INPUT = 3
    }
}
