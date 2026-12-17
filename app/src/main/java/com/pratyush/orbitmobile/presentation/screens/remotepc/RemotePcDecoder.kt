package com.pratyush.orbitmobile.presentation.screens.remotepc

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency H.264 MediaCodec decoder rendering directly onto a SurfaceView's Surface.
 * Uses a dedicated output-drain thread so decoded frames render immediately even when
 * the Windows desktop is static and no new input frames are arriving.
 */
class RemotePcDecoder {

    private val lock = Any()
    @Volatile
    private var codec: MediaCodec? = null
    private var configuredWidth: Int = 0
    private var configuredHeight: Int = 0
    private var awaitingKeyFrame: Boolean = true
    private val draining = AtomicBoolean(false)
    private var drainThread: Thread? = null

    fun configure(surface: Surface, width: Int, height: Int, mimeType: String = MediaFormat.MIMETYPE_VIDEO_AVC) {
        if (width < 16 || height < 16 || !surface.isValid) return

        synchronized(lock) {
            releaseInternal()

            val format = MediaFormat.createVideoFormat(mimeType, width, height).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(width * height * 3 / 2, 1024 * 1024))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }

            val decoder = MediaCodec.createDecoderByType(mimeType)
            decoder.configure(format, surface, null, 0)
            decoder.start()

            codec = decoder
            configuredWidth = width
            configuredHeight = height
            awaitingKeyFrame = true
            startDrainThread(decoder)
        }
    }

    fun isConfiguredFor(width: Int, height: Int): Boolean {
        synchronized(lock) {
            return codec != null && configuredWidth == width && configuredHeight == height
        }
    }

    fun queueFrame(data: ByteArray, timestampHns: Long, isKeyFrame: Boolean) {
        if (data.isEmpty()) return
        val decoder = codec ?: return

        synchronized(lock) {
            val activeDecoder = codec ?: return
            if (activeDecoder !== decoder) return

            if (awaitingKeyFrame) {
                if (!isKeyFrame) return
                awaitingKeyFrame = false
            }

            try {
                val inputIndex = activeDecoder.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    val inputBuffer = activeDecoder.getInputBuffer(inputIndex) ?: return
                    if (data.size > inputBuffer.capacity()) {
                        // Avoid corrupting the H.264 NAL bitstream by truncating a large IDR frame
                        return
                    }
                    inputBuffer.clear()
                    inputBuffer.put(data)
                    val ptsUs = if (timestampHns > 0L) timestampHns / 10L else 0L
                    val flags = if (isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    activeDecoder.queueInputBuffer(inputIndex, 0, data.size, ptsUs, flags)
                }
            } catch (_: IllegalStateException) {
                // Surface or codec may be tearing down during disconnect/rotation
            }
        }
    }

    private fun startDrainThread(decoder: MediaCodec) {
        draining.set(true)
        val thread = Thread({
            val info = MediaCodec.BufferInfo()
            while (draining.get() && codec === decoder) {
                try {
                    val outputIndex = decoder.dequeueOutputBuffer(info, 10_000L)
                    if (outputIndex >= 0) {
                        decoder.releaseOutputBuffer(outputIndex, true)
                    }
                } catch (_: IllegalStateException) {
                    break
                } catch (_: Throwable) {
                    break
                }
            }
        }, "RemotePcDecoder-Drain").apply {
            isDaemon = true
            start()
        }
        drainThread = thread
    }

    fun release() {
        draining.set(false)
        val thread = drainThread
        drainThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(150L) }
        }
        synchronized(lock) {
            releaseInternal()
        }
    }

    private fun releaseInternal() {
        draining.set(false)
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
