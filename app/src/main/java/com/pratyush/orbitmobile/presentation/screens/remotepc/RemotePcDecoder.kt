package com.pratyush.orbitmobile.presentation.screens.remotepc

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface

/**
 * Low-latency H.264 MediaCodec decoder rendering directly onto a SurfaceView's Surface.
 */
class RemotePcDecoder {

    private val lock = Any()
    private var codec: MediaCodec? = null
    private var configuredWidth: Int = 0
    private var configuredHeight: Int = 0
    private var awaitingKeyFrame: Boolean = true
    private val bufferInfo = MediaCodec.BufferInfo()

    fun configure(surface: Surface, width: Int, height: Int, mimeType: String = MediaFormat.MIMETYPE_VIDEO_AVC) {
        synchronized(lock) {
            releaseInternal()

            val safeWidth = width.coerceAtLeast(16)
            val safeHeight = height.coerceAtLeast(16)

            val format = MediaFormat.createVideoFormat(mimeType, safeWidth, safeHeight).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, safeWidth * safeHeight)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }

            val decoder = MediaCodec.createDecoderByType(mimeType)
            decoder.configure(format, surface, null, 0)
            decoder.start()

            codec = decoder
            configuredWidth = safeWidth
            configuredHeight = safeHeight
            awaitingKeyFrame = true
        }
    }

    fun isConfiguredFor(width: Int, height: Int): Boolean {
        synchronized(lock) {
            return codec != null && configuredWidth == width && configuredHeight == height
        }
    }

    fun queueFrame(data: ByteArray, timestampHns: Long, isKeyFrame: Boolean) {
        synchronized(lock) {
            val decoder = codec ?: return
            if (awaitingKeyFrame) {
                if (!isKeyFrame) return
                awaitingKeyFrame = false
            }

            try {
                val inputIndex = decoder.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    val inputBuffer = decoder.getInputBuffer(inputIndex) ?: return
                    inputBuffer.clear()
                    inputBuffer.put(data, 0, minOf(data.size, inputBuffer.capacity()))
                    val ptsUs = if (timestampHns > 0L) timestampHns / 10L else 0L
                    val flags = if (isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    decoder.queueInputBuffer(inputIndex, 0, minOf(data.size, inputBuffer.capacity()), ptsUs, flags)
                }

                drainOutput(decoder)
            } catch (_: IllegalStateException) {
                // Surface or codec may be tearing down during disconnect/rotation
            }
        }
    }

    private fun drainOutput(decoder: MediaCodec) {
        while (true) {
            val outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 0)
            if (outputIndex >= 0) {
                decoder.releaseOutputBuffer(outputIndex, true)
            } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                // Format handled internally by Surface
                continue
            } else {
                break
            }
        }
    }

    fun release() {
        synchronized(lock) {
            releaseInternal()
        }
    }

    private fun releaseInternal() {
        val current = codec
        codec = null
        configuredWidth = 0
        configuredHeight = 0
        awaitingKeyFrame = true
        if (current != null) {
            runCatching { current.stop() }
            runCatching { current.release() }
        }
    }
}
