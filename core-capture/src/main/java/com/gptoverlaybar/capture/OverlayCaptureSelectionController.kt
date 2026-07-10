package com.gptoverlaybar.capture

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import com.gptoverlaybar.debug.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class OverlayCaptureSelectionController(context: Context) : CaptureSelectionController {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeView: View? = null

    override suspend fun select(mode: CaptureSelectionMode): CaptureSelection = withContext(Dispatchers.Main.immediate) {
        if (!Settings.canDrawOverlays(appContext)) {
            throw IllegalStateException("캡처 방식을 선택할 오버레이 권한이 없습니다.")
        }
        check(activeView == null) { "A capture selection is already active" }
        when (mode) {
            CaptureSelectionMode.FULL_SCREEN -> {
                DebugLog.d("CaptureSelection", "configured full screen selected")
                return@withContext CaptureSelection.FullScreen
            }
            CaptureSelectionMode.REGION -> {
                DebugLog.d("CaptureSelection", "configured region selector requested")
                return@withContext awaitRegionSelection()
            }
            CaptureSelectionMode.ASK -> Unit
        }
        awaitModeChoice()
    }

    private suspend fun awaitModeChoice(): CaptureSelection =
        suspendCancellableCoroutine { continuation ->
            val choice = LayoutInflater.from(appContext).inflate(R.layout.capture_choice, null)
            fun cancelSelection() {
                removeActiveView()
                DebugLog.d("CaptureSelection", "selection cancelled")
                continuation.cancel(CancellationException("캡처 선택 취소"))
            }
            choice.findViewById<View>(R.id.closeChoiceButton).setOnClickListener {
                cancelSelection()
            }
            choice.findViewById<View>(R.id.fullScreenChoice).setOnClickListener {
                removeActiveView()
                if (continuation.isActive) {
                    DebugLog.d("CaptureSelection", "full screen selected")
                    continuation.resume(CaptureSelection.FullScreen)
                }
            }
            choice.findViewById<View>(R.id.regionChoice).setOnClickListener {
                removeActiveView()
                if (continuation.isActive) showRegionSelector(continuation)
            }
            continuation.invokeOnCancellation { mainHandler.post { removeActiveView() } }
            addOverlay(choice, focusable = true, continuation::resumeWithException)
            DebugLog.d("CaptureSelection", "capture mode chooser shown")
        }

    private suspend fun awaitRegionSelection(): CaptureSelection =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { mainHandler.post { removeActiveView() } }
            showRegionSelector(continuation)
        }

    private fun showRegionSelector(
        continuation: kotlinx.coroutines.CancellableContinuation<CaptureSelection>
    ) {
        val root = LayoutInflater.from(appContext).inflate(R.layout.capture_region_overlay, null)
        val regionView = root.findViewById<CaptureRegionView>(R.id.captureRegionView)
        root.findViewById<View>(R.id.cancelRegionButton).setOnClickListener {
            removeActiveView()
            DebugLog.d("CaptureSelection", "region selection cancelled")
            continuation.cancel(CancellationException("영역 선택 취소"))
        }
        root.findViewById<View>(R.id.confirmRegionButton).setOnClickListener {
            val bounds = regionView.selectedScreenBounds()
            removeActiveView()
            if (continuation.isActive) {
                DebugLog.d("CaptureSelection", "region selected bounds=$bounds")
                continuation.resume(CaptureSelection.Region(bounds))
            }
        }
        addOverlay(root, focusable = true, continuation::resumeWithException)
        DebugLog.d("CaptureSelection", "region selector shown")
    }

    private fun addOverlay(
        view: View,
        focusable: Boolean,
        onError: (Throwable) -> Unit
    ) {
        val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setFitInsetsTypes(0)
            }
        }
        try {
            windowManager.addView(view, params)
            activeView = view
        } catch (tr: Throwable) {
            DebugLog.e("CaptureSelection", "failed to add selection overlay", tr)
            onError(tr)
        }
    }

    private fun removeActiveView() {
        val view = activeView ?: return
        activeView = null
        try {
            windowManager.removeView(view)
        } catch (tr: Throwable) {
            DebugLog.e("CaptureSelection", "failed to remove selection overlay", tr)
        }
    }
}
