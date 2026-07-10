package com.gptoverlaybar.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import com.gptoverlaybar.debug.DebugLog
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class ProjectionSession(
    private val context: Context,
    private val projection: MediaProjection,
    private val handler: Handler,
    private val onProjectionStopped: () -> Unit
) {
    private val persistentCapturer: PersistentProjectionCapturer?
    private val legacyCapturer: LegacyProjectionCapturer?
    @Volatile private var closed = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            DebugLog.d("Capture", "MediaProjection onStop")
            closeResources()
            onProjectionStopped()
        }
    }

    init {
        projection.registerCallback(projectionCallback, handler)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            persistentCapturer = PersistentProjectionCapturer(context, projection, handler)
            legacyCapturer = null
            DebugLog.d("Capture", "persistent virtual display created for Android 14+")
        } else {
            persistentCapturer = null
            legacyCapturer = LegacyProjectionCapturer(context, projection, handler)
            DebugLog.d("Capture", "single-shot virtual display mode enabled")
        }
    }

    suspend fun capture(): Bitmap {
        check(!closed) { "MediaProjection session is closed" }
        DebugLog.d("Capture", "frame requested")
        val bitmap = persistentCapturer?.capture() ?: requireNotNull(legacyCapturer).capture()
        DebugLog.d("Capture", "frame captured ${bitmap.width}x${bitmap.height}")
        return bitmap
    }

    fun close() {
        if (closed) return
        closed = true
        closeResources()
        try {
            projection.unregisterCallback(projectionCallback)
        } catch (tr: Throwable) {
            DebugLog.e("Capture", "projection callback unregister failed", tr)
        }
        try {
            projection.stop()
        } catch (tr: Throwable) {
            DebugLog.e("Capture", "projection stop failed", tr)
        }
    }

    private fun closeResources() {
        if (closed && persistentCapturer == null) return
        closed = true
        persistentCapturer?.close()
    }
}

private class PersistentProjectionCapturer(
    context: Context,
    projection: MediaProjection,
    private val handler: Handler
) {
    private val metrics = context.resources.displayMetrics
    private val lock = Any()
    private var pending: CancellableContinuation<Bitmap>? = null
    private var cachedImage: Image? = null
    private val reader = ImageReader.newInstance(
        metrics.widthPixels,
        metrics.heightPixels,
        PixelFormat.RGBA_8888,
        2
    )
    private val virtualDisplay: VirtualDisplay
    @Volatile private var closed = false

    init {
        reader.setOnImageAvailableListener({ imageReader ->
            try {
                val previous = synchronized(lock) {
                    cachedImage.also { cachedImage = null }
                }
                previous?.close()
                val image = imageReader.acquireLatestImage() ?: return@setOnImageAvailableListener
                var continuation: CancellableContinuation<Bitmap>? = null
                synchronized(lock) {
                    val waiting = pending
                    if (waiting?.isActive == true) {
                        pending = null
                        continuation = waiting
                    } else {
                        pending = null
                        cachedImage = image
                    }
                }
                continuation?.let { convertAndResume(image, it) }
            } catch (tr: Throwable) {
                if (!closed) DebugLog.e("Capture", "frame cache update failed", tr)
            }
        }, handler)
        virtualDisplay = projection.createVirtualDisplay(
            "gptbar-cap",
            metrics.widthPixels,
            metrics.heightPixels,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
    }

    suspend fun capture(): Bitmap = suspendCancellableCoroutine { cont ->
        var image: Image? = null
        var failure: Throwable? = null
        synchronized(lock) {
            when {
                closed -> failure = IllegalStateException("Capture display is closed")
                pending != null -> failure = IllegalStateException("A capture is already in progress")
                else -> {
                    image = cachedImage
                    cachedImage = null
                    if (image == null) pending = cont
                }
            }
        }
        failure?.let {
            cont.resumeWithException(it)
            return@suspendCancellableCoroutine
        }
        image?.let { cached -> handler.post { convertAndResume(cached, cont) } }
        cont.invokeOnCancellation {
            synchronized(lock) {
                if (pending === cont) pending = null
            }
        }
    }

    fun close() {
        val waiting: CancellableContinuation<Bitmap>?
        val image: Image?
        synchronized(lock) {
            if (closed) return
            closed = true
            waiting = pending
            pending = null
            image = cachedImage
            cachedImage = null
        }
        waiting?.cancel(IllegalStateException("Capture display closed"))
        image?.close()
        virtualDisplay.release()
        reader.close()
    }

    private fun convertAndResume(image: Image, continuation: CancellableContinuation<Bitmap>) {
        if (!continuation.isActive) {
            image.close()
            return
        }
        try {
            val plane = image.planes[0]
            val rowPadding = plane.rowStride - plane.pixelStride * image.width
            val padded = Bitmap.createBitmap(
                image.width + rowPadding / plane.pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            padded.copyPixelsFromBuffer(plane.buffer)
            val result = Bitmap.createBitmap(
                padded,
                0,
                0,
                metrics.widthPixels,
                metrics.heightPixels
            )
            if (result !== padded) padded.recycle()
            continuation.resume(result)
        } catch (tr: Throwable) {
            continuation.resumeWithException(tr)
        } finally {
            image.close()
        }
    }
}

private class LegacyProjectionCapturer(
    private val context: Context,
    private val projection: MediaProjection,
    private val handler: Handler
) {
    suspend fun capture(): Bitmap = suspendCancellableCoroutine { cont ->
        val m = context.resources.displayMetrics
        val reader = ImageReader.newInstance(m.widthPixels, m.heightPixels, PixelFormat.RGBA_8888, 2)
        projection.registerCallback(object : MediaProjection.Callback() {}, handler)
        val vd = projection.createVirtualDisplay("gptbar-cap",
            m.widthPixels, m.heightPixels, m.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler)
        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            val plane = img.planes[0]
            val rowPadding = plane.rowStride - plane.pixelStride * img.width
            val bmp = Bitmap.createBitmap(img.width + rowPadding / plane.pixelStride,
                img.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(plane.buffer)
            img.close(); vd.release(); r.close()
            cont.resume(Bitmap.createBitmap(bmp, 0, 0, m.widthPixels, m.heightPixels))
        }, handler)
    }
}
