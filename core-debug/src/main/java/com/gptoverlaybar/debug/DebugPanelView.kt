package com.gptoverlaybar.debug

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DebugPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val logAdapter = DebugLineAdapter()
    private var collectJob: Job? = null
    private val recyclerView: RecyclerView
    private val capturePreview: ImageView
    private var previewBitmap: Bitmap? = null

    init {
        LayoutInflater.from(context).inflate(R.layout.view_debug_panel, this, true)
        recyclerView = findViewById(R.id.logRecyclerView)
        capturePreview = findViewById(R.id.capturePreview)
        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.adapter = logAdapter

        findViewById<Button>(R.id.copyAllButton).setOnClickListener {
            val lines = DebugLog.lines.value
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(
                ClipData.newPlainText("GptOverlayBar DebugLog", lines.joinToString("\n"))
            )
            DebugLog.d("DebugPanel", "copied ${lines.size} lines")
        }
        findViewById<Button>(R.id.lastCaptureButton).setOnClickListener {
            val bitmap = DebugPanelDependencies.actions?.loadLastCapturePreview()
            previewBitmap?.recycle()
            previewBitmap = bitmap
            capturePreview.setImageBitmap(bitmap)
            capturePreview.visibility = if (bitmap == null) GONE else VISIBLE
            if (bitmap == null) {
                DebugLog.e("DebugPanel", "last capture preview is unavailable")
            } else {
                DebugLog.d("DebugPanel", "last capture preview shown")
            }
        }
        findViewById<Button>(R.id.selectorCheckButton).setOnClickListener {
            DebugPanelDependencies.actions?.checkGatewaySelectors()
                ?: DebugLog.e("DebugPanel", "selector checker is not configured")
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        DebugLog.d("DebugPanel", "attached")
        collectJob?.cancel()
        collectJob = scope.launch {
            DebugLog.lines.collectLatest { lines ->
                logAdapter.submit(lines)
                if (lines.isNotEmpty()) {
                    recyclerView.scrollToPosition(lines.lastIndex)
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        DebugLog.d("DebugPanel", "detached")
        collectJob?.cancel()
        collectJob = null
        capturePreview.setImageDrawable(null)
        previewBitmap?.recycle()
        previewBitmap = null
        super.onDetachedFromWindow()
    }

    private class DebugLineAdapter : RecyclerView.Adapter<DebugLineViewHolder>() {
        private var lines: List<String> = emptyList()

        fun submit(next: List<String>) {
            lines = next
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DebugLineViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_debug_line, parent, false) as TextView
            return DebugLineViewHolder(view)
        }

        override fun onBindViewHolder(holder: DebugLineViewHolder, position: Int) {
            holder.bind(lines[position])
        }

        override fun getItemCount(): Int = lines.size
    }

    private class DebugLineViewHolder(
        private val textView: TextView
    ) : RecyclerView.ViewHolder(textView) {
        fun bind(line: String) {
            textView.text = line
        }
    }
}
