package com.gptoverlaybar.capture

import android.graphics.Bitmap
import com.gptoverlaybar.debug.DebugLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout

internal object CaptureRuntime {
    private val _isReady = MutableStateFlow(false)
    val isReady = _isReady.asStateFlow()

    @Volatile
    private var session: ProjectionSession? = null

    fun install(next: ProjectionSession) {
        session?.close()
        session = next
        _isReady.value = true
        DebugLog.d("Capture", "projection session ready")
    }

    fun clear(expected: ProjectionSession? = null) {
        val current = session
        if (expected != null && current !== expected) {
            return
        }
        session = null
        _isReady.value = false
        current?.close()
        DebugLog.d("Capture", "projection session cleared")
    }

    suspend fun capture(): Bitmap {
        val active = session ?: throw ProjectionUnavailableException("화면 캡처 권한이 필요합니다.")
        return try {
            withTimeout(12_000) { active.capture() }
        } catch (tr: Throwable) {
            DebugLog.e("Capture", "capture failed", tr)
            throw tr
        }
    }
}
