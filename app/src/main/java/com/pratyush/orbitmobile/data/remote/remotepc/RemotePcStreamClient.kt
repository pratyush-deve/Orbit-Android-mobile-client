package com.pratyush.orbitmobile.data.remote.remotepc

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

enum class RemotePcPacketType(val code: Byte) {
    AUTH_REQUEST(0x01),
    AUTH_OK(0x02),
    AUTH_FAIL(0x03),
    VIDEO_CONFIG(0x10),
    VIDEO_KEYFRAME(0x11),
    VIDEO_FRAME(0x12),
    PING(0x20),
    STREAM_STOP(0x30);

    companion object {
        fun fromCode(code: Byte): RemotePcPacketType? = entries.firstOrNull { it.code == code }
    }
}

data class RemotePcPacket(
    val type: RemotePcPacketType,
    val sequence: Long,
    val timestampHns: Long,
    val payload: ByteArray
)

/**
 * Dedicated authenticated binary TCP video stream client for ORBIT Remote PC (port 8769).
 */
class RemotePcStreamClient {

    interface Listener {
        fun onAuthenticated(width: Int, height: Int, fps: Int, codec: String)
        fun onVideoConfig(width: Int, height: Int, fps: Int)
        fun onVideoFrame(data: ByteArray, timestampHns: Long, isKeyFrame: Boolean)
        fun onDisconnected(reason: String?)
        fun onError(message: String)
    }

    private val running = AtomicBoolean(false)
    @Volatile
    private var socket: Socket? = null
    @Volatile
    private var outputStream: OutputStream? = null
    private val sendLock = Any()
    private val outboundSeq = java.util.concurrent.atomic.AtomicLong(2L)

    fun isConnected(): Boolean = running.get() && outputStream != null && socket?.isClosed == false

    fun sendControlPacket(typeCode: Byte, payload: ByteArray): Boolean {
        val out = outputStream ?: return false
        if (!running.get()) return false
        return try {
            val packet = buildRawPacket(typeCode, outboundSeq.getAndIncrement(), 0L, payload)
            synchronized(sendLock) {
                out.write(packet)
                out.flush()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun connectAndStream(
        host: String,
        port: Int,
        authToken: String,
        listener: Listener
    ) {
        if (!running.compareAndSet(false, true)) return

        var localSocket: Socket? = null
        try {
            localSocket = Socket().apply {
                tcpNoDelay = true
                soTimeout = 15_000
                connect(InetSocketAddress(host, port), 5_000)
            }
            socket = localSocket
            val out = localSocket.getOutputStream()
            outputStream = out
            val input = DataInputStream(localSocket.getInputStream())

            // 1. Send AUTH_REQUEST with ORBIT AuthToken
            sendPacket(
                out = out,
                type = RemotePcPacketType.AUTH_REQUEST,
                sequence = 1L,
                timestampHns = 0L,
                payload = authToken.toByteArray(Charsets.UTF_8)
            )

            // 2. Wait for AUTH_OK or AUTH_FAIL
            val authResp = readPacket(input)
            if (authResp == null) {
                listener.onError("Connection closed during authentication")
                return
            }

            when (authResp.type) {
                RemotePcPacketType.AUTH_FAIL -> {
                    val reason = authResp.payload.toString(Charsets.UTF_8).ifBlank { "Unauthorized" }
                    listener.onError("Authentication failed: $reason")
                    return
                }
                RemotePcPacketType.AUTH_OK -> {
                    val meta = runCatching { JSONObject(authResp.payload.toString(Charsets.UTF_8)) }.getOrNull()
                    val width = meta?.optInt("width", 1920) ?: 1920
                    val height = meta?.optInt("height", 1080) ?: 1080
                    val fps = meta?.optInt("fps", 30) ?: 30
                    val codec = meta?.optString("codec", "video/avc") ?: "video/avc"
                    listener.onAuthenticated(width, height, fps, codec)
                }
                else -> {
                    listener.onError("Unexpected handshake packet: ${authResp.type}")
                    return
                }
            }

            // 3. Read continuous video frames
            while (running.get() && !localSocket.isClosed) {
                val packet = readPacket(input) ?: break
                when (packet.type) {
                    RemotePcPacketType.VIDEO_CONFIG -> {
                        if (packet.payload.size >= 12) {
                            val buf = ByteBuffer.wrap(packet.payload).order(ByteOrder.BIG_ENDIAN)
                            val w = buf.int
                            val h = buf.int
                            val fps = buf.int
                            listener.onVideoConfig(w, h, fps)
                        }
                    }
                    RemotePcPacketType.VIDEO_KEYFRAME -> {
                        listener.onVideoFrame(packet.payload, packet.timestampHns, isKeyFrame = true)
                    }
                    RemotePcPacketType.VIDEO_FRAME -> {
                        listener.onVideoFrame(packet.payload, packet.timestampHns, isKeyFrame = false)
                    }
                    RemotePcPacketType.STREAM_STOP -> {
                        listener.onDisconnected("Stream stopped by PC")
                        return
                    }
                    RemotePcPacketType.PING -> {
                        // Keep-alive packet; no action needed
                    }
                    else -> Unit
                }
            }

            if (running.get()) {
                listener.onDisconnected("Disconnected from PC")
            }
        } catch (e: Exception) {
            if (running.get()) {
                listener.onError(e.message ?: "Stream connection error")
            }
        } finally {
            running.set(false)
            outputStream = null
            socket = null
            runCatching { localSocket?.close() }
        }
    }

    fun disconnect() {
        val wasRunning = running.getAndSet(false)
        val out = outputStream
        if (wasRunning && out != null) {
            runCatching {
                sendPacket(out, RemotePcPacketType.STREAM_STOP, 0L, 0L, ByteArray(0))
            }
        }
        runCatching { socket?.close() }
        socket = null
        outputStream = null
    }

    companion object {
        const val HEADER_SIZE = 21
        const val MAX_PAYLOAD_BYTES = 16 * 1024 * 1024
        private val MAGIC = byteArrayOf('O'.code.toByte(), 'R'.code.toByte(), 'P'.code.toByte(), 'C'.code.toByte())

        fun buildPacket(
            type: RemotePcPacketType,
            sequence: Long,
            timestampHns: Long,
            payload: ByteArray
        ): ByteArray = buildRawPacket(type.code, sequence, timestampHns, payload)

        fun buildRawPacket(
            typeCode: Byte,
            sequence: Long,
            timestampHns: Long,
            payload: ByteArray
        ): ByteArray {
            val buf = ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.BIG_ENDIAN)
            buf.put(MAGIC)
            buf.put(typeCode)
            buf.putInt(sequence.toInt())
            buf.putLong(timestampHns)
            buf.putInt(payload.size)
            if (payload.isNotEmpty()) {
                buf.put(payload)
            }
            return buf.array()
        }

        fun sendPacket(
            out: OutputStream,
            type: RemotePcPacketType,
            sequence: Long,
            timestampHns: Long,
            payload: ByteArray
        ) {
            out.write(buildPacket(type, sequence, timestampHns, payload))
            out.flush()
        }

        @Throws(IOException::class)
        fun readPacket(input: InputStream): RemotePcPacket? {
            val dataInput = input as? DataInputStream ?: DataInputStream(input)
            val header = ByteArray(HEADER_SIZE)
            try {
                dataInput.readFully(header)
            } catch (_: IOException) {
                return null
            }

            if (header[0] != MAGIC[0] || header[1] != MAGIC[1] || header[2] != MAGIC[2] || header[3] != MAGIC[3]) {
                throw IOException("Invalid ORPC packet magic")
            }

            val type = RemotePcPacketType.fromCode(header[4])
                ?: throw IOException("Unknown packet type: ${header[4]}")

            val buf = ByteBuffer.wrap(header, 5, HEADER_SIZE - 5).order(ByteOrder.BIG_ENDIAN)
            val sequence = buf.int.toLong() and 0xFFFFFFFFL
            val timestampHns = buf.long
            val payloadLength = buf.int

            if (payloadLength < 0 || payloadLength > MAX_PAYLOAD_BYTES) {
                throw IOException("Invalid payload length: $payloadLength")
            }

            val payload = ByteArray(payloadLength)
            if (payloadLength > 0) {
                dataInput.readFully(payload)
            }

            return RemotePcPacket(
                type = type,
                sequence = sequence,
                timestampHns = timestampHns,
                payload = payload
            )
        }
    }
}
