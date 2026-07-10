package com.gptoverlaybar.overlay

import android.content.Context
import com.gptoverlaybar.data.PromptRepository

data class OverlayPromptSelection(
    val categoryId: String,
    val categoryName: String,
    val itemId: String,
    val itemName: String,
    val prompt: String,
)

interface OverlayActionHandler {
    fun openSettings(context: Context)
    fun openHistory(context: Context)
    fun openGateway(context: Context)
    suspend fun sendPrompt(context: Context, selection: OverlayPromptSelection)
}

interface OverlayVisibility {
    fun show()
    fun hide()
}

object OverlayDependencies {
    @Volatile
    var promptRepository: PromptRepository? = null

    @Volatile
    var actionHandler: OverlayActionHandler? = null

    @Volatile
    var visibility: OverlayVisibility? = null
}
