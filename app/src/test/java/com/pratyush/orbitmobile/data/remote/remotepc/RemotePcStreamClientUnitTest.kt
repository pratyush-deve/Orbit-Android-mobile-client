package com.pratyush.orbitmobile.data.remote.remotepc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class RemotePcStreamClientUnitTest {

    @Test
    fun buildAndReadPacket_roundTripsHeaderAndPayload() {
        val payload = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65, 0x88.toByte())
        val raw = RemotePcStreamClient.buildPacket(
            type = RemotePcPacketType.VIDEO_KEYFRAME,
            sequence = 42L,
            timestampHns = 123456789L,
            payload = payload
        )

        assertEquals(RemotePcStreamClient.HEADER_SIZE + payload.size, raw.size)
        val parsed = RemotePcStreamClient.readPacket(ByteArrayInputStream(raw))
        assertNotNull(parsed)
        assertEquals(RemotePcPacketType.VIDEO_KEYFRAME, parsed!!.type)
        assertEquals(42L, parsed.sequence)
        assertEquals(123456789L, parsed.timestampHns)
        assertArrayEquals(payload, parsed.payload)
    }

    @Test
    fun connectAndStream_authenticatesAndReceivesConfigAndFrames() {
        val server = ServerSocket(0)
        val port = server.localPort
        val serverThread = Thread {
            server.use { srv ->
                srv.accept().use { client ->
                    val input = client.getInputStream()
                    val out = client.getOutputStream()

                    val authReq = RemotePcStreamClient.readPacket(input)!!
                    assertEquals(RemotePcPacketType.AUTH_REQUEST, authReq.type)
                    assertEquals("my-token", authReq.payload.toString(Charsets.UTF_8))

                    RemotePcStreamClient.sendPacket(
                        out,
                        RemotePcPacketType.AUTH_OK,
                        0L,
                        0L,
                        "{}".toByteArray(Charsets.UTF_8)
                    )

                    val cfgPayload = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
                        .putInt(1728).putInt(1080).putInt(30).array()
                    RemotePcStreamClient.sendPacket(out, RemotePcPacketType.VIDEO_CONFIG, 1L, 0L, cfgPayload)

                    RemotePcStreamClient.sendPacket(
                        out,
                        RemotePcPacketType.VIDEO_KEYFRAME,
                        2L,
                        5000L,
                        byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65)
                    )

                    RemotePcStreamClient.sendPacket(out, RemotePcPacketType.STREAM_STOP, 3L, 0L, ByteArray(0))
                }
            }
        }
        serverThread.start()

        val authLatch = CountDownLatch(1)
        val configLatch = CountDownLatch(1)
        val frameLatch = CountDownLatch(1)
        val disconnectLatch = CountDownLatch(1)
        val configSize = AtomicReference<Pair<Int, Int>>()

        val client = RemotePcStreamClient()
        client.connectAndStream(
            host = "127.0.0.1",
            port = port,
            authToken = "my-token",
            listener = object : RemotePcStreamClient.Listener {
                override fun onAuthenticated(width: Int, height: Int, fps: Int, codec: String) {
                    authLatch.countDown()
                }

                override fun onVideoConfig(width: Int, height: Int, fps: Int) {
                    configSize.set(width to height)
                    configLatch.countDown()
                }

                override fun onVideoFrame(data: ByteArray, timestampHns: Long, isKeyFrame: Boolean) {
                    if (isKeyFrame && timestampHns == 5000L) {
                        frameLatch.countDown()
                    }
                }

                override fun onDisconnected(reason: String?) {
                    disconnectLatch.countDown()
                }

                override fun onError(message: String) = Unit
            }
        )

        assertTrue(authLatch.await(2, TimeUnit.SECONDS))
        assertTrue(configLatch.await(2, TimeUnit.SECONDS))
        assertEquals(1728 to 1080, configSize.get())
        assertTrue(frameLatch.await(2, TimeUnit.SECONDS))
        assertTrue(disconnectLatch.await(2, TimeUnit.SECONDS))
        serverThread.join(2000)
    }

    @Test
    fun connectAndStream_authFailInvokesOnError() {
        val server = ServerSocket(0)
        val port = server.localPort
        val serverThread = Thread {
            server.use { srv ->
                srv.accept().use { client ->
                    val input = client.getInputStream()
                    val out = client.getOutputStream()
                    RemotePcStreamClient.readPacket(input)
                    RemotePcStreamClient.sendPacket(
                        out,
                        RemotePcPacketType.AUTH_FAIL,
                        0L,
                        0L,
                        "Unauthorized".toByteArray(Charsets.UTF_8)
                    )
                }
            }
        }
        serverThread.start()

        val errorMsg = AtomicReference<String>()
        val errorLatch = CountDownLatch(1)
        val client = RemotePcStreamClient()
        client.connectAndStream(
            host = "127.0.0.1",
            port = port,
            authToken = "bad-token",
            listener = object : RemotePcStreamClient.Listener {
                override fun onAuthenticated(width: Int, height: Int, fps: Int, codec: String) = Unit
                override fun onVideoConfig(width: Int, height: Int, fps: Int) = Unit
                override fun onVideoFrame(data: ByteArray, timestampHns: Long, isKeyFrame: Boolean) = Unit
                override fun onDisconnected(reason: String?) = Unit
                override fun onError(message: String) {
                    errorMsg.set(message)
                    errorLatch.countDown()
                }
            }
        )

        assertTrue(errorLatch.await(2, TimeUnit.SECONDS))
        assertTrue(errorMsg.get().contains("Unauthorized"))
        serverThread.join(2000)
    }
}
