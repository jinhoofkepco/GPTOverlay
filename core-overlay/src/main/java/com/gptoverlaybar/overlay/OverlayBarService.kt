package com.gptoverlaybar.overlay

import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.gptoverlaybar.data.PromptCategory
import com.gptoverlaybar.data.PromptItem
import com.gptoverlaybar.debug.DebugLog
import com.gptoverlaybar.debug.DebugPanelView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class OverlayBarService : Service(), OverlayVisibility {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var barView: View
    private lateinit var barLayoutParams: WindowManager.LayoutParams
    private lateinit var categorySpinner: Spinner
    private lateinit var itemSpinner: Spinner
    private lateinit var categoryAdapter: ArrayAdapter<String>
    private lateinit var itemAdapter: ArrayAdapter<String>
    private lateinit var sendButton: TextView
    private lateinit var sendProgress: ProgressBar
    private lateinit var menuControls: LinearLayout
    private lateinit var collapseButton: ImageButton
    private var debugPanelView: DebugPanelView? = null
    private var barAttached = false
    private var categoryCollectJob: Job? = null
    private var selectionPersistJob: Job? = null
    private var categories: List<PromptCategory> = emptyList()
    private var selectedCategoryId: String? = null
    private var selectedItemId: String? = null
    private var isSending = false
    private var isBarCollapsed = false
    private var selectionRestored = false
    private var spinnerListenersAttached = false
    private var isRenderingSpinners = false
    private val selectionStore by lazy { OverlaySelectionStore(applicationContext) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DebugLog.d("OverlayService", "onCreate")
        OverlayDependencies.visibility = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        attachBar()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DebugLog.d("OverlayService", "onStartCommand startId=$startId")
        if (!barAttached) {
            attachBar()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        DebugLog.d("OverlayService", "onDestroy")
        if (OverlayDependencies.visibility === this) {
            OverlayDependencies.visibility = null
        }
        categoryCollectJob?.cancel()
        selectionPersistJob?.cancel()
        serviceScope.cancel()
        removeDebugPanel()
        if (::barView.isInitialized && barAttached) {
            try {
                windowManager.removeView(barView)
                barAttached = false
                DebugLog.d("OverlayService", "bar removed")
            } catch (tr: Throwable) {
                DebugLog.e("OverlayService", "failed to remove bar", tr)
            }
        }
        super.onDestroy()
    }

    private fun attachBar() {
        if (!Settings.canDrawOverlays(this)) {
            DebugLog.e("OverlayService", "overlay permission is missing")
            stopSelf()
            return
        }
        if (::barView.isInitialized && barAttached) {
            DebugLog.d("OverlayService", "bar already attached")
            return
        }

        barView = LayoutInflater.from(this).inflate(R.layout.overlay_bar, null)
        configureControls(barView)

        val dragHandle = barView.findViewById<View>(R.id.dragHandle)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 200 }

        dragHandle.setOnTouchListener(object : View.OnTouchListener {
            private var sx = 0; private var sy = 0; private var dx = 0f; private var dy = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean = when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; dx = e.rawX; dy = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = sx + (e.rawX - dx).toInt(); lp.y = sy + (e.rawY - dy).toInt()
                    windowManager.updateViewLayout(barView, lp); true
                }
                else -> false
            }
        })
        barLayoutParams = lp

        barView.setOnLongClickListener {
            DebugLog.d("OverlayBar", "long press toggles debug panel")
            toggleDebugPanel()
            true
        }
        setChildLongPressToggles(barView)

        try {
            windowManager.addView(barView, lp)
            barAttached = true
            DebugLog.d("OverlayService", "bar attached x=${lp.x} y=${lp.y}")
            centerBarOnScreen(lp)
        } catch (tr: Throwable) {
            DebugLog.e("OverlayService", "failed to attach bar", tr)
            stopSelf()
        }
    }

    private fun configureControls(view: View) {
        categorySpinner = view.findViewById(R.id.category1Spinner)
        itemSpinner = view.findViewById(R.id.category2Spinner)
        categoryAdapter = spinnerAdapter(emptyList())
        itemAdapter = spinnerAdapter(emptyList())
        categorySpinner.adapter = categoryAdapter
        itemSpinner.adapter = itemAdapter
        serviceScope.launch {
            val saved = selectionStore.read()
            selectedCategoryId = saved.categoryId
            selectedItemId = saved.itemId
            selectionRestored = true
            collectCategories()
        }

        sendButton = view.findViewById(R.id.sendButton)
        sendProgress = view.findViewById(R.id.sendProgress)
        menuControls = view.findViewById(R.id.menuControls)
        collapseButton = view.findViewById(R.id.collapseButton)
        sendButton.setOnClickListener { sendSelectedPrompt() }
        collapseButton.setOnClickListener { toggleBarCollapsed() }
        view.findViewById<ImageButton>(R.id.historyButton).setOnClickListener {
            DebugLog.d("OverlayBar", "history clicked")
            OverlayDependencies.actionHandler?.openHistory(this)
                ?: DebugLog.e("OverlayBar", "history handler is not configured")
        }
        view.findViewById<ImageButton>(R.id.settingsButton).setOnClickListener {
            DebugLog.d("OverlayBar", "settings clicked")
            OverlayDependencies.actionHandler?.openSettings(this)
                ?: DebugLog.e("OverlayBar", "settings handler is not configured")
        }
    }

    private fun setChildLongPressToggles(view: View) {
        val listener = View.OnLongClickListener {
            DebugLog.d("OverlayBar", "child long press toggles debug panel")
            toggleDebugPanel()
            true
        }
        view.findViewById<Spinner>(R.id.category1Spinner).setOnLongClickListener(listener)
        view.findViewById<Spinner>(R.id.category2Spinner).setOnLongClickListener(listener)
        view.findViewById<View>(R.id.sendButton).setOnLongClickListener(listener)
        view.findViewById<View>(R.id.historyButton).setOnLongClickListener(listener)
        view.findViewById<View>(R.id.settingsButton).setOnLongClickListener(listener)
        view.findViewById<View>(R.id.collapseButton).setOnLongClickListener(listener)
    }

    private fun toggleBarCollapsed() {
        isBarCollapsed = !isBarCollapsed
        menuControls.visibility = if (isBarCollapsed) View.GONE else View.VISIBLE
        collapseButton.setImageResource(
            if (isBarCollapsed) R.drawable.ic_overlay_expand else R.drawable.ic_overlay_collapse
        )
        collapseButton.contentDescription = if (isBarCollapsed) "메뉴 펼치기" else "메뉴 접기"
        DebugLog.d("OverlayBar", "collapsed=$isBarCollapsed")
        barView.post { clampBarHorizontally(barLayoutParams) }
    }

    private fun spinnerAdapter(values: List<String>): ArrayAdapter<String> {
        return ArrayAdapter(this, R.layout.overlay_spinner_item, ArrayList(values)).also {
            it.setDropDownViewResource(R.layout.overlay_spinner_dropdown_item)
        }
    }

    private fun collectCategories() {
        val repository = OverlayDependencies.promptRepository
        if (repository == null) {
            DebugLog.e("OverlayBar", "prompt repository is not configured")
            return
        }
        categoryCollectJob?.cancel()
        categoryCollectJob = serviceScope.launch {
            try {
                repository.categories.collectLatest { nextCategories ->
                    DebugLog.d("OverlayBar", "categories updated count=${nextCategories.size}")
                    renderCategories(nextCategories)
                }
            } catch (tr: Throwable) {
                if (tr is CancellationException) {
                    throw tr
                }
                DebugLog.e("OverlayBar", "failed to collect categories", tr)
            }
        }
    }

    private fun renderCategories(nextCategories: List<PromptCategory>) {
        isRenderingSpinners = true
        try {
            categories = nextCategories
            if (categories.none { it.id == selectedCategoryId }) {
                selectedCategoryId = categories.firstOrNull { category ->
                    category.items.any { it.id == selectedItemId }
                }?.id ?: categories.firstOrNull()?.id
            }

            categoryAdapter.clear()
            categoryAdapter.addAll(categories.map { it.name })
            categoryAdapter.notifyDataSetChanged()

            val categoryIndex = categories.indexOfFirst { it.id == selectedCategoryId }
            if (categoryIndex >= 0 && categorySpinner.selectedItemPosition != categoryIndex) {
                categorySpinner.setSelection(categoryIndex, false)
            }
            renderItemsForSelectedCategory()
        } finally {
            isRenderingSpinners = false
        }
        if (!spinnerListenersAttached) {
            categorySpinner.onItemSelectedListener = categorySelectionListener()
            itemSpinner.onItemSelectedListener = itemSelectionListener()
            spinnerListenersAttached = true
            DebugLog.d("OverlayBar", "spinner listeners attached after initial restore")
        }
        persistSelection()
    }

    private fun renderItemsForSelectedCategory() {
        val wasRendering = isRenderingSpinners
        isRenderingSpinners = true
        try {
            val category = selectedCategory()
            val items = category?.items.orEmpty()
            if (items.none { it.id == selectedItemId }) {
                selectedItemId = items.firstOrNull()?.id
            }

            itemAdapter.clear()
            itemAdapter.addAll(items.map { it.name })
            itemAdapter.notifyDataSetChanged()

            val itemIndex = items.indexOfFirst { it.id == selectedItemId }
            if (itemIndex >= 0 && itemSpinner.selectedItemPosition != itemIndex) {
                itemSpinner.setSelection(itemIndex, false)
            }
            DebugLog.d(
                "OverlayBar",
                "spinner rendered category=${category?.name.orEmpty()} items=${items.size}"
            )
        } finally {
            isRenderingSpinners = wasRendering
        }
    }

    private fun categorySelectionListener(): AdapterView.OnItemSelectedListener {
        return object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                if (isRenderingSpinners) return
                val category = categories.getOrNull(position)
                val categoryChanged = selectedCategoryId != category?.id
                selectedCategoryId = category?.id
                if (categoryChanged || category?.items?.none { it.id == selectedItemId } != false) {
                    selectedItemId = category?.items?.firstOrNull()?.id
                }
                DebugLog.d("OverlayBar", "category selected ${category?.name.orEmpty()}")
                renderItemsForSelectedCategory()
                persistSelection()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
                if (categories.isEmpty()) {
                    selectedCategoryId = null
                    selectedItemId = null
                    DebugLog.d("OverlayBar", "category nothing selected")
                    persistSelection()
                }
            }
        }
    }

    private fun itemSelectionListener(): AdapterView.OnItemSelectedListener {
        return object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                if (isRenderingSpinners) return
                val item = selectedCategory()?.items?.getOrNull(position)
                selectedItemId = item?.id
                DebugLog.d("OverlayBar", "item selected ${item?.name.orEmpty()}")
                persistSelection()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {
                if (selectedCategory()?.items.isNullOrEmpty()) {
                    selectedItemId = null
                    DebugLog.d("OverlayBar", "item nothing selected")
                    persistSelection()
                }
            }
        }
    }

    private fun sendSelectedPrompt() {
        if (isSending) {
            DebugLog.d("OverlayBar", "duplicate send ignored")
            return
        }
        val category = selectedCategory()
        val item = selectedItem()
        if (category == null || item == null) {
            DebugLog.e("OverlayBar", "send clicked without selected prompt")
            Toast.makeText(this, "보낼 프롬프트를 선택해 주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        DebugLog.d(
            "OverlayBar",
            "send clicked category=${category.name} item=${item.name} prompt=${item.prompt}"
        )
        val handler = OverlayDependencies.actionHandler
        if (handler == null) {
            DebugLog.e("OverlayBar", "send handler is not configured")
            Toast.makeText(this, "전송 기능을 준비하지 못했습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        setSending(true)
        serviceScope.launch {
            try {
                handler.sendPrompt(
                    this@OverlayBarService,
                    OverlayPromptSelection(
                        categoryId = category.id,
                        categoryName = category.name,
                        itemId = item.id,
                        itemName = item.name,
                        prompt = item.prompt,
                    )
                )
                DebugLog.d("OverlayBar", "send pipeline completed")
            } catch (tr: Throwable) {
                if (tr is CancellationException) throw tr
                DebugLog.e("OverlayBar", "send pipeline failed", tr)
                Toast.makeText(
                    this@OverlayBarService,
                    tr.message ?: "전송에 실패했습니다.",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                setSending(false)
            }
        }
    }

    private fun setSending(sending: Boolean) {
        isSending = sending
        sendButton.isEnabled = !sending
        sendButton.visibility = if (sending) View.INVISIBLE else View.VISIBLE
        sendProgress.visibility = if (sending) View.VISIBLE else View.GONE
        categorySpinner.isEnabled = !sending
        itemSpinner.isEnabled = !sending
        DebugLog.d("OverlayBar", "sending=$sending")
    }

    private fun selectedCategory(): PromptCategory? {
        return categories.firstOrNull { it.id == selectedCategoryId }
    }

    private fun selectedItem(): PromptItem? {
        return selectedCategory()?.items?.firstOrNull { it.id == selectedItemId }
    }

    override fun show() {
        if (::barView.isInitialized && barView.visibility != View.VISIBLE) {
            barView.visibility = View.VISIBLE
            DebugLog.d("OverlayService", "bar shown")
        }
    }

    override fun hide() {
        removeDebugPanel()
        if (::barView.isInitialized && barView.visibility == View.VISIBLE) {
            barView.visibility = View.GONE
            DebugLog.d("OverlayService", "bar hidden")
        }
    }

    private fun toggleDebugPanel() {
        if (debugPanelView == null) {
            showDebugPanel()
        } else {
            removeDebugPanel()
        }
    }

    private fun showDebugPanel() {
        if (!Settings.canDrawOverlays(this)) {
            DebugLog.e("OverlayService", "cannot show debug panel without overlay permission")
            return
        }
        val panelView = DebugPanelView(this)
        val panelParams = WindowManager.LayoutParams(
            minOf(dp(360), resources.displayMetrics.widthPixels),
            dp(440),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 260
        }
        try {
            windowManager.addView(panelView, panelParams)
            debugPanelView = panelView
            DebugLog.d("OverlayService", "debug panel attached")
        } catch (tr: Throwable) {
            DebugLog.e("OverlayService", "failed to attach debug panel", tr)
        }
    }

    private fun removeDebugPanel() {
        val panelView = debugPanelView ?: return
        try {
            windowManager.removeView(panelView)
            DebugLog.d("OverlayService", "debug panel removed")
        } catch (tr: Throwable) {
            DebugLog.e("OverlayService", "failed to remove debug panel", tr)
        } finally {
            debugPanelView = null
        }
    }

    private fun persistSelection() {
        if (!selectionRestored) return
        selectionPersistJob?.cancel()
        selectionPersistJob = serviceScope.launch {
            selectionStore.save(OverlaySelection(selectedCategoryId, selectedItemId))
        }
    }

    private fun centerBarOnScreen(lp: WindowManager.LayoutParams) {
        barView.post {
            if (!barAttached || barView.width <= 0 || barView.height <= 0) return@post
            val screenWidth = resources.displayMetrics.widthPixels
            val screenHeight = resources.displayMetrics.heightPixels
            lp.x = ((screenWidth - barView.width) / 2).coerceAtLeast(0)
            lp.y = ((screenHeight - barView.height) / 2).coerceAtLeast(0)
            try {
                windowManager.updateViewLayout(barView, lp)
                DebugLog.d(
                    "OverlayPosition",
                    "startup centered x=${lp.x} y=${lp.y} bar=${barView.width}x${barView.height} screen=${screenWidth}x$screenHeight"
                )
            } catch (tr: Throwable) {
                DebugLog.e("OverlayPosition", "failed to center bar", tr)
            }
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun clampBarHorizontally(lp: WindowManager.LayoutParams) {
        if (!barAttached || barView.width <= 0) return
        val maxX = (resources.displayMetrics.widthPixels - barView.width).coerceAtLeast(0)
        val clampedX = lp.x.coerceIn(0, maxX)
        if (clampedX == lp.x) return
        lp.x = clampedX
        try {
            windowManager.updateViewLayout(barView, lp)
            DebugLog.d("OverlayPosition", "clamped x=$clampedX width=${barView.width}")
        } catch (tr: Throwable) {
            DebugLog.e("OverlayPosition", "failed to clamp bar", tr)
        }
    }
}
