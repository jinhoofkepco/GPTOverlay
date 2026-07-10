package com.gptoverlaybar.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.media.projection.MediaProjectionConfig
import android.os.Build
import androidx.core.content.ContextCompat
import com.gptoverlaybar.debug.DebugLog
import kotlinx.coroutines.flow.StateFlow

class MediaProjectionCaptureController(context: Context) : CaptureController {
    private val appContext = context.applicationContext
    private val projectionManager =
        appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

    override val isReady: StateFlow<Boolean> = CaptureRuntime.isReady

    override fun createConsentIntent(): Intent {
        DebugLog.d("Capture", "screen capture consent requested")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            projectionManager.createScreenCaptureIntent(
                MediaProjectionConfig.createConfigForDefaultDisplay()
            )
        } else {
            projectionManager.createScreenCaptureIntent()
        }
    }

    override fun startSession(resultCode: Int, data: Intent) {
        require(resultCode == Activity.RESULT_OK) { "MediaProjection consent was not granted" }
        val serviceIntent = Intent(appContext, CaptureService::class.java)
            .setAction(CaptureService.ACTION_START)
            .putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
            .putExtra(CaptureService.EXTRA_RESULT_DATA, data)
        ContextCompat.startForegroundService(appContext, serviceIntent)
        DebugLog.d("Capture", "capture foreground service start requested")
    }

    override fun stopSession() {
        appContext.stopService(Intent(appContext, CaptureService::class.java))
        DebugLog.d("Capture", "capture foreground service stop requested")
    }

    override suspend fun capture() = CaptureRuntime.capture()
}
