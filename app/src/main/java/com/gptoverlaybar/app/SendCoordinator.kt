package com.gptoverlaybar.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.widget.Toast
import com.gptoverlaybar.capture.CaptureController
import com.gptoverlaybar.capture.CaptureSelection
import com.gptoverlaybar.capture.CaptureSelectionController
import com.gptoverlaybar.capture.CaptureSelectionMode
import com.gptoverlaybar.capture.ProjectionUnavailableException
import com.gptoverlaybar.data.AnswerRecord
import com.gptoverlaybar.data.AnswerRepository
import com.gptoverlaybar.data.AnswerType
import com.gptoverlaybar.debug.DebugLog
import com.gptoverlaybar.gateway.GatewayController
import com.gptoverlaybar.overlay.OverlayVisibility
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicReference
import java.util.UUID

data class CapturedScreen(
    val path: String,
    val imageBase64: String,
)

data class AnswerMetadata(
    val categoryId: String,
    val categoryName: String,
    val promptItemId: String,
    val promptItemName: String,
)

class SendCoordinator(
    context: Context,
    private val capturer: CaptureController,
    private val selectionController: CaptureSelectionController,
    private val gateway: GatewayController,
    private val answerRepository: AnswerRepository,
    private val overlayVisibility: () -> OverlayVisibility?
) {
    private val appContext = context.applicationContext
    private val sendMutex = Mutex()
    private val lastCapturePath = AtomicReference<String?>(null)

    suspend fun send(
        prompt: String,
        captureMode: CaptureSelectionMode,
        answerMetadata: AnswerMetadata,
    ) {
        sendMutex.withLock {
            DebugLog.d("SendCoordinator", "pipeline started promptChars=${prompt.length}")
            gateway.closePanel()
            val captured = captureScreen(runId = null, captureMode = captureMode)
            Toast.makeText(appContext, "캡처 저장: ${captured.path}", Toast.LENGTH_LONG).show()
            val response = gateway.query(prompt, captured.imageBase64)
            val answer = AnswerRecord(
                id = "answer-${UUID.randomUUID()}",
                type = AnswerType.SINGLE_PROMPT,
                categoryId = answerMetadata.categoryId,
                categoryName = answerMetadata.categoryName,
                promptItemId = answerMetadata.promptItemId,
                promptItemName = answerMetadata.promptItemName,
                prompt = prompt,
                response = response.text,
                responseHtml = response.html,
                capturePath = captured.path,
                createdAtEpochMs = System.currentTimeMillis(),
            )
            answerRepository.upsert(answer)
            DebugLog.d(
                "SendCoordinator",
                "pipeline completed answer=${answer.id} responseChars=${response.text.length}"
            )
        }
    }

    suspend fun captureForSequence(
        runId: String,
        captureMode: CaptureSelectionMode,
    ): CapturedScreen = sendMutex.withLock {
        DebugLog.d("SendCoordinator", "sequence capture started run=$runId")
        gateway.closePanel()
        captureScreen(runId, captureMode)
    }

    suspend fun loadCaptureBase64(path: String): String = withContext(Dispatchers.IO) {
        val file = File(path)
        check(file.isFile) { "저장된 캡처를 찾지 못했습니다." }
        Base64.encodeToString(file.readBytes(), Base64.NO_WRAP).also {
            DebugLog.d("SendCoordinator", "stored capture encoded path=$path base64Chars=${it.length}")
        }
    }

    fun loadLastCapturePreview(): Bitmap? {
        val path = lastCapturePath.get() ?: newestCapture()?.absolutePath ?: return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val sample = calculateSampleSize(bounds.outWidth, bounds.outHeight, 900, 900)
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
                .also { DebugLog.d("SendCoordinator", "preview loaded path=$path sample=$sample") }
        } catch (tr: Throwable) {
            DebugLog.e("SendCoordinator", "failed to load capture preview path=$path", tr)
            null
        }
    }

    private suspend fun captureScreen(
        runId: String?,
        captureMode: CaptureSelectionMode,
    ): CapturedScreen {
        ensureProjectionReady()
        val selection = selectionController.select(captureMode)
        DebugLog.d(
            "SendCoordinator",
            "capture mode=$captureMode selection=$selection run=${runId.orEmpty()}"
        )
        val visibility = overlayVisibility()
        visibility?.hide()
            ?: DebugLog.e("SendCoordinator", "overlay visibility is unavailable")
        val fullBitmap = try {
            delay(150)
            capturer.capture()
        } finally {
            visibility?.show()
        }
        val bitmap = try {
            cropCapture(fullBitmap, selection)
        } catch (tr: Throwable) {
            fullBitmap.recycle()
            throw tr
        }
        if (bitmap !== fullBitmap) fullBitmap.recycle()
        return try {
            val path = saveCapture(bitmap, runId)
            lastCapturePath.set(path)
            val imageBase64 = encodePng(bitmap)
            DebugLog.d(
                "SendCoordinator",
                "capture ready path=$path base64Chars=${imageBase64.length} run=${runId.orEmpty()}"
            )
            CapturedScreen(path, imageBase64)
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun saveCapture(bitmap: Bitmap, runId: String?): String = withContext(Dispatchers.IO) {
        val directory = if (runId == null) {
            File(appContext.cacheDir, "captures")
        } else {
            File(appContext.filesDir, "sequence-runs/$runId")
        }.apply { mkdirs() }
        val file = if (runId == null) {
            File(directory, "capture-${System.currentTimeMillis()}.png")
        } else {
            File(directory, "source.png")
        }
        FileOutputStream(file).use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                "PNG compression failed"
            }
        }
        if (runId == null) pruneOldCaptures(directory) else pruneOldSequenceRuns(directory.parentFile)
        file.absolutePath
    }

    private suspend fun encodePng(bitmap: Bitmap): String = withContext(Dispatchers.Default) {
        val output = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
            "PNG encoding failed"
        }
        Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
    }

    private fun cropCapture(bitmap: Bitmap, selection: CaptureSelection): Bitmap {
        if (selection is CaptureSelection.FullScreen) {
            DebugLog.d("SendCoordinator", "using full capture ${bitmap.width}x${bitmap.height}")
            return bitmap
        }
        val requested = (selection as CaptureSelection.Region).bounds
        val left = requested.left.coerceIn(0, bitmap.width - 1)
        val top = requested.top.coerceIn(0, bitmap.height - 1)
        val right = requested.right.coerceIn(left + 1, bitmap.width)
        val bottom = requested.bottom.coerceIn(top + 1, bitmap.height)
        val cropped = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        DebugLog.d(
            "SendCoordinator",
            "capture cropped requested=$requested actual=[$left,$top,$right,$bottom] " +
                "size=${cropped.width}x${cropped.height}"
        )
        return cropped
    }

    private fun requestProjectionRecovery() {
        DebugLog.d("SendCoordinator", "projection unavailable; opening recovery consent")
        val intent = Intent(appContext, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_REQUEST_CAPTURE, true)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        appContext.startActivity(intent)
    }

    private suspend fun ensureProjectionReady() {
        if (capturer.isReady.value) return
        val token = CaptureRecoveryEvents.begin()
        try {
            requestProjectionRecovery()
            val granted = withTimeoutOrNull(PROJECTION_CONSENT_TIMEOUT_MS) {
                CaptureRecoveryEvents.await(token)
            } ?: false
            if (!granted) {
                throw ProjectionUnavailableException("화면 캡처 동의가 필요합니다.")
            }
            val ready = withTimeoutOrNull(PROJECTION_START_TIMEOUT_MS) {
                capturer.isReady.first { it }
            } != null
            if (!ready) {
                throw ProjectionUnavailableException("화면 캡처 시작을 준비하지 못했습니다.")
            }
            DebugLog.d("SendCoordinator", "projection recovered token=$token; pipeline continuing")
        } finally {
            CaptureRecoveryEvents.clear(token)
        }
    }

    private fun newestCapture(): File? {
        return File(appContext.cacheDir, "captures")
            .listFiles { file -> file.extension.equals("png", ignoreCase = true) }
            ?.maxByOrNull { it.lastModified() }
    }

    private fun pruneOldCaptures(directory: File) {
        directory.listFiles { file -> file.extension.equals("png", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_CAPTURE_FILES)
            ?.forEach { old ->
                if (old.delete()) DebugLog.d("SendCoordinator", "old capture removed ${old.name}")
            }
    }

    private fun pruneOldSequenceRuns(parent: File?) {
        parent?.listFiles(File::isDirectory)
            ?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_SEQUENCE_RUN_DIRECTORIES)
            ?.forEach { old ->
                if (old.deleteRecursively()) {
                    DebugLog.d("SendCoordinator", "old sequence capture removed ${old.name}")
                }
            }
    }

    private fun calculateSampleSize(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Int {
        var sample = 1
        while (width / sample > maxWidth * 2 || height / sample > maxHeight * 2) sample *= 2
        return sample
    }

    private companion object {
        const val MAX_CAPTURE_FILES = 10
        const val MAX_SEQUENCE_RUN_DIRECTORIES = 5
        const val PROJECTION_CONSENT_TIMEOUT_MS = 90_000L
        const val PROJECTION_START_TIMEOUT_MS = 10_000L
    }
}
