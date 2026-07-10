package com.gptoverlaybar.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.gptoverlaybar.debug.DebugLog

class CaptureService : Service() {
    private lateinit var captureThread: HandlerThread
    private lateinit var captureHandler: Handler
    private var activeSession: ProjectionSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        captureThread = HandlerThread("gptbar-capture").also { it.start() }
        captureHandler = Handler(captureThread.looper)
        createNotificationChannel()
        DebugLog.d("CaptureService", "onCreate")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DebugLog.d("CaptureService", "onStartCommand action=${intent?.action} startId=$startId")
        when (intent?.action) {
            ACTION_STOP -> stopSelf()
            ACTION_START -> startProjection(intent)
            else -> if (activeSession == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun startProjection(intent: Intent) {
        startCaptureForeground()
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val resultData = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultData == null) {
            DebugLog.e("CaptureService", "projection result data is missing")
            stopSelf()
            return
        }
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = manager.getMediaProjection(resultCode, resultData)
            var createdSession: ProjectionSession? = null
            val session = ProjectionSession(this, projection, captureHandler) {
                createdSession?.let { CaptureRuntime.clear(it) }
                stopSelf()
            }
            createdSession = session
            activeSession?.close()
            activeSession = session
            CaptureRuntime.install(session)
            DebugLog.d("CaptureService", "MediaProjection session installed")
        } catch (tr: Throwable) {
            DebugLog.e("CaptureService", "failed to start MediaProjection", tr)
            CaptureRuntime.clear()
            stopSelf()
        }
    }

    override fun onDestroy() {
        DebugLog.d("CaptureService", "onDestroy")
        val session = activeSession
        activeSession = null
        CaptureRuntime.clear(session)
        captureThread.quitSafely()
        super.onDestroy()
    }

    private fun startCaptureForeground() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
    }

    private fun buildNotification(): Notification {
        val hideIntent = Intent(ACTION_HIDE_OVERLAY).setPackage(packageName)
        val showIntent = Intent(ACTION_SHOW_OVERLAY).setPackage(packageName)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_capture_notification)
            .setContentTitle("GPT Overlay 화면 캡처")
            .setContentText("화면 캡처 세션이 실행 중입니다")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "바 숨김", PendingIntent.getBroadcast(this, 10, hideIntent, flags))
            .addAction(0, "바 표시", PendingIntent.getBroadcast(this, 11, showIntent, flags))
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "화면 캡처",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "GPT Overlay의 화면 캡처 세션"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_START = "com.gptoverlaybar.capture.START"
        const val ACTION_STOP = "com.gptoverlaybar.capture.STOP"
        const val ACTION_HIDE_OVERLAY = "com.gptoverlaybar.action.HIDE_OVERLAY"
        const val ACTION_SHOW_OVERLAY = "com.gptoverlaybar.action.SHOW_OVERLAY"
        const val EXTRA_RESULT_CODE = "capture_result_code"
        const val EXTRA_RESULT_DATA = "capture_result_data"
        private const val CHANNEL_ID = "gptbar_capture"
        private const val NOTIFICATION_ID = 7103
    }
}
