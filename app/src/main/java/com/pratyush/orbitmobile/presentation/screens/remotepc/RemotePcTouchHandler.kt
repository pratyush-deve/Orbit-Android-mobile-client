package com.pratyush.orbitmobile.presentation.screens.remotepc

import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcInputClient
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcMouseAction
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcMouseButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot

data class RenderedViewportRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
)

/**
 * Pure letterbox-aware coordinate mapper between Android container pixels
 * and normalized [0f, 1f] Windows desktop coordinates.
 */
object RemotePcViewportMapper {

    fun computeRenderedRect(
        containerWidth: Float,
        containerHeight: Float,
        videoWidth: Int,
        videoHeight: Int
    ): RenderedViewportRect {
        if (containerWidth <= 0f || containerHeight <= 0f || videoWidth <= 0 || videoHeight <= 0) {
            return RenderedViewportRect(0f, 0f, 0f, 0f)
        }
        val containerAspect = containerWidth / containerHeight
        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()

        return if (containerAspect > videoAspect) {
            // Pillarboxed (black bars on left & right)
            val renderedH = containerHeight
            val renderedW = renderedH * videoAspect
            val left = (containerWidth - renderedW) / 2f
            RenderedViewportRect(left = left, top = 0f, width = renderedW, height = renderedH)
        } else {
            // Letterboxed (black bars on top & bottom)
            val renderedW = containerWidth
            val renderedH = renderedW / videoAspect
            val top = (containerHeight - renderedH) / 2f
            RenderedViewportRect(left = 0f, top = top, width = renderedW, height = renderedH)
        }
    }

    /**
     * Maps touch coordinates in container pixels to normalized [0f, 1f] desktop coordinates.
     * Returns null when the touch falls inside black letterbox/pillarbox margins.
     */
    fun mapTouchToNormalized(
        touchX: Float,
        touchY: Float,
        containerWidth: Float,
        containerHeight: Float,
        videoWidth: Int,
        videoHeight: Int
    ): Pair<Float, Float>? {
        val rect = computeRenderedRect(containerWidth, containerHeight, videoWidth, videoHeight)
        if (rect.width <= 0f || rect.height <= 0f) return null

        val right = rect.left + rect.width
        val bottom = rect.top + rect.height
        if (touchX < rect.left || touchX > right || touchY < rect.top || touchY > bottom) {
            return null
        }

        val normX = ((touchX - rect.left) / rect.width).coerceIn(0f, 1f)
        val normY = ((touchY - rect.top) / rect.height).coerceIn(0f, 1f)
        return normX to normY
    }
}

interface RemotePcGestureSink {
    fun onMove(normX: Float, normY: Float)
    fun onLeftClick(normX: Float, normY: Float)
    fun onDoubleClick(normX: Float, normY: Float)
    fun onRightClick(normX: Float, normY: Float)
    fun onLeftDown(normX: Float, normY: Float)
    fun onLeftUp(normX: Float, normY: Float)
    fun onScroll(deltaX: Int, deltaY: Int)
}

class InputClientGestureSink(
    private val inputClient: RemotePcInputClient,
    private val onFeedback: (String) -> Unit
) : RemotePcGestureSink {
    override fun onMove(normX: Float, normY: Float) {
        inputClient.sendMouseMove(normX, normY)
    }

    override fun onLeftClick(normX: Float, normY: Float) {
        inputClient.sendMouseButton(RemotePcMouseButton.LEFT, RemotePcMouseAction.CLICK, normX, normY)
        onFeedback("Click")
    }

    override fun onDoubleClick(normX: Float, normY: Float) {
        inputClient.sendMouseButton(RemotePcMouseButton.LEFT, RemotePcMouseAction.DOUBLE_CLICK, normX, normY)
        onFeedback("Double Click")
    }

    override fun onRightClick(normX: Float, normY: Float) {
        inputClient.sendMouseButton(RemotePcMouseButton.RIGHT, RemotePcMouseAction.CLICK, normX, normY)
        onFeedback("Right Click")
    }

    override fun onLeftDown(normX: Float, normY: Float) {
        inputClient.sendMouseButton(RemotePcMouseButton.LEFT, RemotePcMouseAction.DOWN, normX, normY)
        onFeedback("Drag")
    }

    override fun onLeftUp(normX: Float, normY: Float) {
        inputClient.sendMouseButton(RemotePcMouseButton.LEFT, RemotePcMouseAction.UP, normX, normY)
    }

    override fun onScroll(deltaX: Int, deltaY: Int) {
        inputClient.sendScroll(deltaX, deltaY)
    }
}

/**
 * Deterministic touch gesture state machine for Remote PC:
 * - Single tap -> Left click
 * - Double tap -> Double click
 * - Long press -> Right click (no left click on release)
 * - 1-finger drag -> Continuous pointer move
 * - Tap-then-drag -> Click-and-drag (Left Down -> Move -> Left Up)
 * - 2-finger drag -> Vertical & horizontal scroll (no accidental clicks)
 */
class RemotePcTouchController(
    private val sink: RemotePcGestureSink,
    private val scope: CoroutineScope,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var downX = 0f
    private var downY = 0f
    private var downNormX = 0f
    private var downNormY = 0f
    private var downTimeMs = 0L
    private var isDragging = false
    private var isClickDragging = false
    private var isTwoFingerScrolling = false
    private var longPressTriggered = false
    private var ignoreCurrentGesture = false

    private var lastTapUpTimeMs = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var lastTapNormX = 0f
    private var lastTapNormY = 0f
    private var pendingSingleTapJob: Job? = null
    private var longPressJob: Job? = null

    private var prevScrollCentroidX = 0f
    private var prevScrollCentroidY = 0f
    private var scrollAccumX = 0f
    private var scrollAccumY = 0f

    fun onSinglePointerDown(touchX: Float, touchY: Float, norm: Pair<Float, Float>?) {
        longPressJob?.cancel()
        if (norm == null) {
            ignoreCurrentGesture = true
            return
        }

        val now = clockMs()
        ignoreCurrentGesture = false
        downX = touchX
        downY = touchY
        downNormX = norm.first
        downNormY = norm.second
        downTimeMs = now
        isDragging = false
        isClickDragging = false
        isTwoFingerScrolling = false
        longPressTriggered = false

        // If a second touch lands quickly near the first tap, prepare for double-tap or tap-then-drag
        val withinTapWindow = (now - lastTapUpTimeMs) <= DOUBLE_TAP_WINDOW_MS &&
            hypot((touchX - lastTapX).toDouble(), (touchY - lastTapY).toDouble()) <= DOUBLE_TAP_SLOP_PX

        if (!withinTapWindow) {
            longPressJob = scope.launch {
                delay(LONG_PRESS_MS)
                if (!isDragging && !isTwoFingerScrolling && !ignoreCurrentGesture) {
                    longPressTriggered = true
                    sink.onRightClick(downNormX, downNormY)
                }
            }
        }
    }

    fun onSinglePointerMove(touchX: Float, touchY: Float, norm: Pair<Float, Float>?) {
        if (ignoreCurrentGesture || isTwoFingerScrolling || longPressTriggered || norm == null) return

        val dist = hypot((touchX - downX).toDouble(), (touchY - downY).toDouble())
        if (!isDragging && dist >= TOUCH_SLOP_PX) {
            isDragging = true
            longPressJob?.cancel()

            val now = clockMs()
            val isTapThenDrag = (now - lastTapUpTimeMs) <= DOUBLE_TAP_WINDOW_MS &&
                hypot((downX - lastTapX).toDouble(), (downY - lastTapY).toDouble()) <= DOUBLE_TAP_SLOP_PX

            if (isTapThenDrag) {
                pendingSingleTapJob?.cancel()
                pendingSingleTapJob = null
                lastTapUpTimeMs = 0L
                isClickDragging = true
                sink.onLeftDown(downNormX, downNormY)
            }
        }

        if (isDragging) {
            sink.onMove(norm.first, norm.second)
        }
    }

    fun onSinglePointerUp(touchX: Float, touchY: Float, norm: Pair<Float, Float>?) {
        longPressJob?.cancel()
        if (ignoreCurrentGesture) {
            ignoreCurrentGesture = false
            return
        }

        val releaseNormX = norm?.first ?: downNormX
        val releaseNormY = norm?.second ?: downNormY

        if (isClickDragging) {
            sink.onLeftUp(releaseNormX, releaseNormY)
            isClickDragging = false
            isDragging = false
            return
        }

        if (isTwoFingerScrolling) {
            isTwoFingerScrolling = false
            return
        }

        if (longPressTriggered || isDragging) {
            isDragging = false
            longPressTriggered = false
            return
        }

        val now = clockMs()
        val isSecondTap = pendingSingleTapJob?.isActive == true &&
            (now - lastTapUpTimeMs) <= DOUBLE_TAP_WINDOW_MS &&
            hypot((touchX - lastTapX).toDouble(), (touchY - lastTapY).toDouble()) <= DOUBLE_TAP_SLOP_PX

        if (isSecondTap) {
            pendingSingleTapJob?.cancel()
            pendingSingleTapJob = null
            lastTapUpTimeMs = 0L
            sink.onDoubleClick(releaseNormX, releaseNormY)
        } else {
            lastTapUpTimeMs = now
            lastTapX = touchX
            lastTapY = touchY
            lastTapNormX = releaseNormX
            lastTapNormY = releaseNormY
            pendingSingleTapJob?.cancel()
            pendingSingleTapJob = scope.launch {
                delay(DOUBLE_TAP_WINDOW_MS)
                sink.onLeftClick(lastTapNormX, lastTapNormY)
            }
        }
    }

    fun onTwoFingerStart(centroidX: Float, centroidY: Float) {
        longPressJob?.cancel()
        pendingSingleTapJob?.cancel()
        if (isClickDragging) {
            sink.onLeftUp(downNormX, downNormY)
            isClickDragging = false
        }
        isDragging = false
        longPressTriggered = false
        isTwoFingerScrolling = true
        prevScrollCentroidX = centroidX
        prevScrollCentroidY = centroidY
        scrollAccumX = 0f
        scrollAccumY = 0f
    }

    fun onTwoFingerMove(centroidX: Float, centroidY: Float) {
        if (!isTwoFingerScrolling) return
        val dx = centroidX - prevScrollCentroidX
        val dy = centroidY - prevScrollCentroidY
        prevScrollCentroidX = centroidX
        prevScrollCentroidY = centroidY

        scrollAccumX += dx * SCROLL_SENSITIVITY
        scrollAccumY += dy * SCROLL_SENSITIVITY

        val emitX = scrollAccumX.toInt()
        val emitY = scrollAccumY.toInt()
        if (emitX != 0 || emitY != 0) {
            scrollAccumX -= emitX
            scrollAccumY -= emitY
            sink.onScroll(emitX, emitY)
        }
    }

    fun onGestureCancelled() {
        longPressJob?.cancel()
        if (isClickDragging) {
            sink.onLeftUp(downNormX, downNormY)
            isClickDragging = false
        }
        isDragging = false
        isTwoFingerScrolling = false
        longPressTriggered = false
    }

    companion object {
        const val TOUCH_SLOP_PX = 18f
        const val DOUBLE_TAP_SLOP_PX = 48f
        const val DOUBLE_TAP_WINDOW_MS = 200L
        const val LONG_PRESS_MS = 480L
        const val SCROLL_SENSITIVITY = 2.5f
    }
}
