package com.gptoverlaybar.debug

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object DebugLog {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()
    fun d(tag: String, msg: String) {
        android.util.Log.d("GptBar/$tag", msg)
        val t = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
        _lines.update { (it + "$t [$tag] $msg").takeLast(300) }
    }
    fun e(tag: String, msg: String, tr: Throwable? = null) {
        d(tag, "ERROR $msg ${tr?.stackTraceToString().orEmpty()}")
    }
}
