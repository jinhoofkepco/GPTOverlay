package com.gptoverlaybar.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.gptoverlaybar.debug.DebugLog

class GptOverlayBarApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        AppGraph.init(this)
        DebugLog.d("Application", "onCreate")
    }
}
