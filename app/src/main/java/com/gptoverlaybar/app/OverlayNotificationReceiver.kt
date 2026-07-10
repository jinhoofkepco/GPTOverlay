package com.gptoverlaybar.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.gptoverlaybar.capture.CaptureService
import com.gptoverlaybar.debug.DebugLog
import com.gptoverlaybar.overlay.OverlayDependencies

class OverlayNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AppGraph.ensure(context)
        when (intent.action) {
            CaptureService.ACTION_HIDE_OVERLAY -> {
                OverlayDependencies.visibility?.hide()
                DebugLog.d("CaptureNotification", "hide overlay action")
            }
            CaptureService.ACTION_SHOW_OVERLAY -> {
                val visibility = OverlayDependencies.visibility
                if (visibility == null && Settings.canDrawOverlays(context)) {
                    context.startService(Intent(context, com.gptoverlaybar.overlay.OverlayBarService::class.java))
                    DebugLog.d("CaptureNotification", "overlay service restarted from notification")
                } else {
                    visibility?.show()
                }
                DebugLog.d("CaptureNotification", "show overlay action")
            }
            else -> DebugLog.e("CaptureNotification", "unknown action=${intent.action}")
        }
    }
}
