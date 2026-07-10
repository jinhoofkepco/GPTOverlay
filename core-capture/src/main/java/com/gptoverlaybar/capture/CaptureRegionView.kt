package com.gptoverlaybar.capture

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.gptoverlaybar.debug.DebugLog
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class CaptureRegionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val density = resources.displayMetrics.density
    private val selection = RectF()
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_SELECTION
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_SELECTION
        style = Paint.Style.FILL
    }
    private val handleInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val touchRadius = 32f * density
    private val handleRadius = 10f * density
    private val minimumSize = 32f * density
    private val edgeMargin = 0f
    private val reservedBottom = 0f
    private var activeMode = DragMode.NONE
    private var lastX = 0f
    private var lastY = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (selection.isEmpty) {
            val usableBottom = max(edgeMargin + minimumSize, h - reservedBottom)
            selection.set(
                max(edgeMargin, w * 0.10f),
                max(edgeMargin, h * 0.18f),
                min(w - edgeMargin, w * 0.90f),
                min(usableBottom - edgeMargin, h * 0.72f)
            )
            DebugLog.d("CaptureRegion", "view sized ${w}x$h fullEdges=true initial=$selection")
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), selection.top, dimPaint)
        canvas.drawRect(0f, selection.bottom, width.toFloat(), height.toFloat(), dimPaint)
        canvas.drawRect(0f, selection.top, selection.left, selection.bottom, dimPaint)
        canvas.drawRect(selection.right, selection.top, width.toFloat(), selection.bottom, dimPaint)
        canvas.drawRect(selection, borderPaint)
        handlePoints().forEach { (x, y) ->
            canvas.drawCircle(x, y, handleRadius, handlePaint)
            canvas.drawCircle(x, y, handleRadius * 0.48f, handleInnerPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeMode = hitTest(event.x, event.y)
                if (activeMode == DragMode.NONE) return false
                lastX = event.x
                lastY = event.y
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeMode == DragMode.NONE) return false
                val dx = event.x - lastX
                val dy = event.y - lastY
                updateSelection(activeMode, dx, dy)
                lastX = event.x
                lastY = event.y
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val handled = activeMode != DragMode.NONE
                activeMode = DragMode.NONE
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return handled
            }
        }
        return false
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    fun selectedScreenBounds(): Rect {
        val location = IntArray(2)
        getLocationOnScreen(location)
        return Rect(
            (selection.left + location[0]).toInt(),
            (selection.top + location[1]).toInt(),
            (selection.right + location[0]).toInt(),
            (selection.bottom + location[1]).toInt()
        ).also { bounds ->
            DebugLog.d(
                "CaptureRegion",
                "selected view=${width}x$height location=${location[0]},${location[1]} local=$selection screen=$bounds"
            )
        }
    }

    private fun hitTest(x: Float, y: Float): DragMode {
        val nearLeft = abs(x - selection.left) <= touchRadius
        val nearRight = abs(x - selection.right) <= touchRadius
        val nearTop = abs(y - selection.top) <= touchRadius
        val nearBottom = abs(y - selection.bottom) <= touchRadius
        val insideHorizontal = x in (selection.left - touchRadius)..(selection.right + touchRadius)
        val insideVertical = y in (selection.top - touchRadius)..(selection.bottom + touchRadius)
        return when {
            nearLeft && nearTop -> DragMode.TOP_LEFT
            nearRight && nearTop -> DragMode.TOP_RIGHT
            nearLeft && nearBottom -> DragMode.BOTTOM_LEFT
            nearRight && nearBottom -> DragMode.BOTTOM_RIGHT
            nearLeft && insideVertical -> DragMode.LEFT
            nearRight && insideVertical -> DragMode.RIGHT
            nearTop && insideHorizontal -> DragMode.TOP
            nearBottom && insideHorizontal -> DragMode.BOTTOM
            selection.contains(x, y) -> DragMode.MOVE
            else -> DragMode.NONE
        }
    }

    private fun updateSelection(mode: DragMode, dx: Float, dy: Float) {
        val maxRight = width - edgeMargin
        val maxBottom = height - reservedBottom - edgeMargin
        when (mode) {
            DragMode.MOVE -> {
                val clampedDx = dx.coerceIn(edgeMargin - selection.left, maxRight - selection.right)
                val clampedDy = dy.coerceIn(edgeMargin - selection.top, maxBottom - selection.bottom)
                selection.offset(clampedDx, clampedDy)
            }
            DragMode.LEFT, DragMode.TOP_LEFT, DragMode.BOTTOM_LEFT -> {
                selection.left = (selection.left + dx)
                    .coerceIn(edgeMargin, selection.right - minimumSize)
            }
            DragMode.RIGHT, DragMode.TOP_RIGHT, DragMode.BOTTOM_RIGHT -> {
                selection.right = (selection.right + dx)
                    .coerceIn(selection.left + minimumSize, maxRight)
            }
            else -> Unit
        }
        when (mode) {
            DragMode.TOP, DragMode.TOP_LEFT, DragMode.TOP_RIGHT -> {
                selection.top = (selection.top + dy)
                    .coerceIn(edgeMargin, selection.bottom - minimumSize)
            }
            DragMode.BOTTOM, DragMode.BOTTOM_LEFT, DragMode.BOTTOM_RIGHT -> {
                selection.bottom = (selection.bottom + dy)
                    .coerceIn(selection.top + minimumSize, maxBottom)
            }
            else -> Unit
        }
    }

    private fun handlePoints(): List<Pair<Float, Float>> {
        val centerX = selection.centerX()
        val centerY = selection.centerY()
        return listOf(
            selection.left to selection.top,
            centerX to selection.top,
            selection.right to selection.top,
            selection.left to centerY,
            selection.right to centerY,
            selection.left to selection.bottom,
            centerX to selection.bottom,
            selection.right to selection.bottom
        )
    }

    private enum class DragMode {
        NONE,
        MOVE,
        LEFT,
        TOP,
        RIGHT,
        BOTTOM,
        TOP_LEFT,
        TOP_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_RIGHT
    }

    private companion object {
        const val COLOR_SELECTION = 0xFFFF3B3B.toInt()
    }
}
