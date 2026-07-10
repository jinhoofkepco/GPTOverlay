package com.gptoverlaybar.debug

import android.graphics.Bitmap

interface DebugPanelActions {
    fun loadLastCapturePreview(): Bitmap?
    fun checkGatewaySelectors()
}

object DebugPanelDependencies {
    @Volatile
    var actions: DebugPanelActions? = null
}
