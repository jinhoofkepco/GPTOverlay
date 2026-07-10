package com.gptoverlaybar.app

import com.gptoverlaybar.debug.DebugLog
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

object CaptureRecoveryEvents {
    private data class Result(val token: Long, val granted: Boolean)

    private val nextToken = AtomicLong(0L)
    private val activeToken = AtomicLong(0L)
    private val result = MutableStateFlow<Result?>(null)

    fun begin(): Long {
        val token = nextToken.incrementAndGet()
        activeToken.set(token)
        result.value = null
        DebugLog.d("CaptureRecovery", "request begun token=$token")
        return token
    }

    fun complete(granted: Boolean) {
        val token = activeToken.get()
        if (token == 0L) return
        result.value = Result(token, granted)
        DebugLog.d("CaptureRecovery", "request completed token=$token granted=$granted")
    }

    suspend fun await(token: Long): Boolean = result
        .filterNotNull()
        .first { it.token == token }
        .granted

    fun clear(token: Long) {
        if (activeToken.compareAndSet(token, 0L)) {
            result.value = null
            DebugLog.d("CaptureRecovery", "request cleared token=$token")
        }
    }
}
