package com.pratyush.orbitmobile.presentation.screens.remotepc

import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcInputClient
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcKeyAction
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcModifier
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcMouseAction
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcMouseButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RemotePcTouchAndInputUnitTest {

    private class RecordingSink : RemotePcGestureSink {
        val events = mutableListOf<String>()
        override fun onMove(normX: Float, normY: Float) { events.add("MOVE:${"%.2f".format(normX)},${"%.2f".format(normY)}") }
        override fun onLeftClick(normX: Float, normY: Float) { events.add("LCLICK:${"%.2f".format(normX)},${"%.2f".format(normY)}") }
        override fun onDoubleClick(normX: Float, normY: Float) { events.add("DCLICK:${"%.2f".format(normX)},${"%.2f".format(normY)}") }
        override fun onRightClick(normX: Float, normY: Float) { events.add("RCLICK:${"%.2f".format(normX)},${"%.2f".format(normY)}") }
        override fun onLeftDown(normX: Float, normY: Float) { events.add("LDOWN") }
        override fun onLeftUp(normX: Float, normY: Float) { events.add("LUP") }
        override fun onScroll(deltaX: Int, deltaY: Int) { events.add("SCROLL:$deltaX,$deltaY") }
    }

    @Test
    fun viewportMapper_handlesPillarboxMarginsAndNormalization() {
        // Phone 2400x1080 displaying 1728x1080 => 336px black bars on left and right
        val leftMargin = RemotePcViewportMapper.mapTouchToNormalized(100f, 540f, 2400f, 1080f, 1728, 1080)
        assertNull(leftMargin)

        val rightMargin = RemotePcViewportMapper.mapTouchToNormalized(2200f, 540f, 2400f, 1080f, 1728, 1080)
        assertNull(rightMargin)

        val center = RemotePcViewportMapper.mapTouchToNormalized(1200f, 540f, 2400f, 1080f, 1728, 1080)
        assertNotNull(center)
        assertEquals(0.5f, center!!.first, 0.001f)
        assertEquals(0.5f, center.second, 0.001f)

        val topLeft = RemotePcViewportMapper.mapTouchToNormalized(336f, 0f, 2400f, 1080f, 1728, 1080)
        assertNotNull(topLeft)
        assertEquals(0f, topLeft!!.first, 0.001f)
        assertEquals(0f, topLeft.second, 0.001f)
    }

    @Test
    fun touchController_singleTapAndDoubleTapAndDragAndScroll() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var now = 1000L
            val sink = RecordingSink()
            val controller = RemotePcTouchController(sink, scope) { now }

            // 1. Single tap
            controller.onSinglePointerDown(500f, 500f, 0.5f to 0.5f)
            now += 50L
            controller.onSinglePointerUp(500f, 500f, 0.5f to 0.5f)
            Thread.sleep(260L)
            assertTrue(sink.events.contains("LCLICK:0.50,0.50"))

            // 2. Double tap
            sink.events.clear()
            now = 2000L
            controller.onSinglePointerDown(500f, 500f, 0.5f to 0.5f)
            now += 40L
            controller.onSinglePointerUp(500f, 500f, 0.5f to 0.5f)
            now += 60L
            controller.onSinglePointerDown(505f, 502f, 0.5f to 0.5f)
            now += 40L
            controller.onSinglePointerUp(505f, 502f, 0.5f to 0.5f)
            assertTrue(sink.events.contains("DCLICK:0.50,0.50"))

            // 3. Long press -> right click without left click
            sink.events.clear()
            now = 3000L
            controller.onSinglePointerDown(600f, 400f, 0.6f to 0.4f)
            Thread.sleep(540L)
            controller.onSinglePointerUp(600f, 400f, 0.6f to 0.4f)
            assertEquals(listOf("RCLICK:0.60,0.40"), sink.events)

            // 4. Two-finger scroll -> scroll without click
            sink.events.clear()
            controller.onSinglePointerDown(400f, 400f, 0.4f to 0.4f)
            controller.onTwoFingerStart(400f, 400f)
            controller.onTwoFingerMove(400f, 440f)
            controller.onGestureCancelled()
            assertTrue(sink.events.any { it.startsWith("SCROLL:") })
            assertTrue(sink.events.none { it.startsWith("LCLICK") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun inputClient_encodesBinaryPayloadsCorrectly() {
        val move = RemotePcInputClient.encodeMovePayload(0.25f, 0.75f)
        val moveBuf = ByteBuffer.wrap(move).order(ByteOrder.BIG_ENDIAN)
        assertEquals(0.25f, moveBuf.float, 0.0001f)
        assertEquals(0.75f, moveBuf.float, 0.0001f)

        val btn = RemotePcInputClient.encodeMouseButtonPayload(
            RemotePcMouseButton.RIGHT,
            RemotePcMouseAction.CLICK,
            0.5f,
            0.5f
        )
        assertEquals(10, btn.size)
        assertEquals(RemotePcMouseButton.RIGHT.code, btn[0])
        assertEquals(RemotePcMouseAction.CLICK.code, btn[1])

        val key = RemotePcInputClient.encodeKeyPayload(
            RemotePcKeyAction.PRESS,
            0x43,
            RemotePcModifier.CTRL
        )
        assertEquals(4, key.size)
        assertEquals(RemotePcKeyAction.PRESS.code, key[0])
        assertEquals(0x43.toShort(), ByteBuffer.wrap(key, 1, 2).order(ByteOrder.BIG_ENDIAN).short)
        assertEquals(RemotePcModifier.CTRL.toByte(), key[3])

        val relMove = RemotePcInputClient.encodeRelativeMovePayload(-12, 34)
        val relBuf = ByteBuffer.wrap(relMove).order(ByteOrder.BIG_ENDIAN)
        assertEquals(-12, relBuf.int)
        assertEquals(34, relBuf.int)

        val relBtn = RemotePcInputClient.encodeRelativeButtonPayload(RemotePcMouseButton.LEFT, RemotePcMouseAction.CLICK)
        assertEquals(2, relBtn.size)
        assertEquals(RemotePcMouseButton.LEFT.code, relBtn[0])
        assertEquals(RemotePcMouseAction.CLICK.code, relBtn[1])
    }
}
