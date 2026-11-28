package com.pratyush.orbitmobile.data.remote.remotepc

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class RemotePcMouseButton(val code: Byte) {
    LEFT(0),
    RIGHT(1),
    MIDDLE(2)
}

enum class RemotePcMouseAction(val code: Byte) {
    UP(0),
    DOWN(1),
    CLICK(2),
    DOUBLE_CLICK(3)
}

enum class RemotePcKeyAction(val code: Byte) {
    UP(0),
    DOWN(1),
    PRESS(2)
}

object RemotePcModifier {
    const val NONE: Int = 0
    const val CTRL: Int = 1 shl 0
    const val ALT: Int = 1 shl 1
    const val SHIFT: Int = 1 shl 2
    const val WIN: Int = 1 shl 3
}

object RemotePcVirtualKeys {
    const val VK_BACK = 0x08
    const val VK_TAB = 0x09
    const val VK_RETURN = 0x0D
    const val VK_SHIFT = 0x10
    const val VK_CONTROL = 0x11
    const val VK_MENU = 0x12 // Alt
    const val VK_ESCAPE = 0x1B
    const val VK_SPACE = 0x20
    const val VK_LEFT = 0x25
    const val VK_UP = 0x26
    const val VK_RIGHT = 0x27
    const val VK_DOWN = 0x28
    const val VK_DELETE = 0x2E
    const val VK_LWIN = 0x5B
    const val VK_A = 0x41
    const val VK_C = 0x43
    const val VK_V = 0x56
    const val VK_X = 0x58
    const val VK_Z = 0x5A
}

/**
 * Low-latency Remote PC input sender that coalesces pointer movement updates
 * and prioritizes discrete clicks, scrolls, and keyboard events.
 */
class RemotePcInputClient(
    private val packetSender: (Byte, ByteArray) -> Boolean
) {
    private val discreteQueue = LinkedBlockingQueue<Pair<Byte, ByteArray>>(256)
    private val pendingMove = AtomicReference<Pair<Float, Float>?>(null)
    private val pendingRelMove = AtomicReference<Pair<Int, Int>?>(null)
    private val running = AtomicBoolean(false)
    private val signalLock = Object()
    private var workerThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        workerThread = Thread({
            while (running.get()) {
                try {
                    val event = discreteQueue.poll()
                    if (event != null) {
                        packetSender(event.first, event.second)
                        continue
                    }

                    val move = pendingMove.getAndSet(null)
                    if (move != null) {
                        packetSender(TYPE_MOUSE_MOVE, encodeMovePayload(move.first, move.second))
                        continue
                    }

                    val relMove = pendingRelMove.getAndSet(null)
                    if (relMove != null) {
                        packetSender(TYPE_MOUSE_MOVE_RELATIVE, encodeRelativeMovePayload(relMove.first, relMove.second))
                        continue
                    }

                    val waited = discreteQueue.poll(16, TimeUnit.MILLISECONDS)
                    if (waited != null) {
                        packetSender(waited.first, waited.second)
                    }
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "OrbitRemotePcInput").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        discreteQueue.clear()
        pendingMove.set(null)
        pendingRelMove.set(null)
        workerThread?.interrupt()
        workerThread = null
    }

    fun sendMouseMove(normX: Float, normY: Float) {
        if (!running.get()) return
        pendingMove.set(normX.coerceIn(0f, 1f) to normY.coerceIn(0f, 1f))
    }

    fun sendMouseMoveRelative(dx: Int, dy: Int) {
        if (!running.get() || (dx == 0 && dy == 0)) return
        pendingRelMove.updateAndGet { prev ->
            if (prev == null) dx to dy
            else (prev.first + dx) to (prev.second + dy)
        }
    }

    fun sendMouseButton(button: RemotePcMouseButton, action: RemotePcMouseAction, normX: Float, normY: Float) {
        if (!running.get()) return
        val payload = encodeMouseButtonPayload(button, action, normX.coerceIn(0f, 1f), normY.coerceIn(0f, 1f))
        discreteQueue.offer(TYPE_MOUSE_BUTTON to payload)
    }

    fun sendMouseButtonAtCurrentPosition(button: RemotePcMouseButton, action: RemotePcMouseAction) {
        if (!running.get()) return
        discreteQueue.offer(TYPE_MOUSE_BUTTON_RELATIVE to encodeRelativeButtonPayload(button, action))
    }

    fun sendScroll(deltaX: Int, deltaY: Int) {
        if (!running.get() || (deltaX == 0 && deltaY == 0)) return
        discreteQueue.offer(TYPE_MOUSE_SCROLL to encodeScrollPayload(deltaX, deltaY))
    }

    fun sendKeyEvent(action: RemotePcKeyAction, vkCode: Int, modifiers: Int = RemotePcModifier.NONE) {
        if (!running.get() || vkCode <= 0 || vkCode > 0xFE) return
        discreteQueue.offer(TYPE_KEY_EVENT to encodeKeyPayload(action, vkCode, modifiers))
    }

    fun sendTextInput(text: String) {
        if (!running.get() || text.isEmpty()) return
        val bytes = text.take(512).toByteArray(Charsets.UTF_8)
        discreteQueue.offer(TYPE_TEXT_INPUT to bytes)
    }

    fun sendReleaseAll() {
        discreteQueue.clear()
        pendingMove.set(null)
        packetSender(TYPE_RELEASE_ALL, ByteArray(0))
    }

    companion object {
        const val TYPE_MOUSE_MOVE: Byte = 0x40
        const val TYPE_MOUSE_BUTTON: Byte = 0x41
        const val TYPE_MOUSE_SCROLL: Byte = 0x42
        const val TYPE_KEY_EVENT: Byte = 0x43
        const val TYPE_TEXT_INPUT: Byte = 0x44
        const val TYPE_RELEASE_ALL: Byte = 0x45
        const val TYPE_MOUSE_MOVE_RELATIVE: Byte = 0x46
        const val TYPE_MOUSE_BUTTON_RELATIVE: Byte = 0x47

        fun encodeRelativeMovePayload(dx: Int, dy: Int): ByteArray =
            ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
                .putInt(dx)
                .putInt(dy)
                .array()

        fun encodeRelativeButtonPayload(button: RemotePcMouseButton, action: RemotePcMouseAction): ByteArray =
            byteArrayOf(button.code, action.code)

        fun encodeMovePayload(normX: Float, normY: Float): ByteArray =
            ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
                .putFloat(normX.coerceIn(0f, 1f))
                .putFloat(normY.coerceIn(0f, 1f))
                .array()

        fun encodeMouseButtonPayload(
            button: RemotePcMouseButton,
            action: RemotePcMouseAction,
            normX: Float,
            normY: Float
        ): ByteArray =
            ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN)
                .put(button.code)
                .put(action.code)
                .putFloat(normX.coerceIn(0f, 1f))
                .putFloat(normY.coerceIn(0f, 1f))
                .array()

        fun encodeScrollPayload(deltaX: Int, deltaY: Int): ByteArray =
            ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
                .putInt(deltaX)
                .putInt(deltaY)
                .array()

        fun encodeKeyPayload(action: RemotePcKeyAction, vkCode: Int, modifiers: Int): ByteArray =
            ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN)
                .put(action.code)
                .putShort(vkCode.toShort())
                .put(modifiers.toByte())
                .array()
    }
}
