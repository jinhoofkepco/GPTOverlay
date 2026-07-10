package com.gptoverlaybar.capture

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.flow.StateFlow

interface ScreenCapturer { suspend fun capture(): Bitmap }

interface CaptureController : ScreenCapturer {
    val isReady: StateFlow<Boolean>
    fun createConsentIntent(): Intent
    fun startSession(resultCode: Int, data: Intent)
    fun stopSession()
}

class ProjectionUnavailableException(message: String) : IllegalStateException(message)

sealed interface CaptureSelection {
    data object FullScreen : CaptureSelection
    data class Region(val bounds: Rect) : CaptureSelection
}

enum class CaptureSelectionMode { ASK, REGION, FULL_SCREEN }

interface CaptureSelectionController {
    suspend fun select(mode: CaptureSelectionMode = CaptureSelectionMode.ASK): CaptureSelection
}
