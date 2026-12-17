package com.pratyush.orbitmobile.core.voice

import android.util.Log
import com.pratyush.orbitmobile.domain.model.ConnectionState
import com.pratyush.orbitmobile.domain.model.VoiceAiResponseState
import com.pratyush.orbitmobile.domain.model.VoiceAiStatus
import com.pratyush.orbitmobile.domain.model.VoiceLanEvent
import com.pratyush.orbitmobile.domain.model.VoiceLanTransport
import com.pratyush.orbitmobile.domain.model.VoiceTransportState
import com.pratyush.orbitmobile.domain.repository.ConnectionRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Real LAN-only HTTP + SSE implementation of [VoiceLanTransport] communicating
 * exclusively with Windows [MobileLanServer] over the authenticated LAN connection.
 * Never falls back to Firebase RTDB and never transmits raw audio.
 */
class LanVoiceTransport(
    private val connectionRepository: ConnectionRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : VoiceLanTransport {

    companion object {
        private const val TAG = "LanVoiceTransport"
        private const val CONNECT_TIMEOUT_MS = 3000
        private const val READ_TIMEOUT_MS = 5000
    }

    private val _transportState = MutableStateFlow(VoiceTransportState.DISCONNECTED)
    override val transportState: StateFlow<VoiceTransportState> = _transportState.asStateFlow()

    private val _aiResponseState = MutableStateFlow(VoiceAiResponseState())
    override val aiResponseState: StateFlow<VoiceAiResponseState> = _aiResponseState.asStateFlow()

    private val eventQueue = Channel<VoiceLanEvent>(
        capacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private var sseJob: Job? = null

    init {
        scope.launch(ioDispatcher) {
            for (event in eventQueue) {
                sendEventInternal(event)
            }
        }
    }

    override suspend fun emit(event: VoiceLanEvent) {
        if (event is VoiceLanEvent.SessionStarted) {
            ensureSseListenerStarted()
        }
        eventQueue.trySend(event)
    }

    override suspend fun submitUtterance(
        sessionId: String?,
        requestId: String,
        utteranceText: String
    ): Boolean {
        val (host, port, token) = currentLanCredentials() ?: run {
            _transportState.value = VoiceTransportState.DISCONNECTED
            _aiResponseState.value = VoiceAiResponseState(
                status = VoiceAiStatus.ERROR,
                activeRequestId = requestId,
                submittedUtterance = utteranceText,
                errorMessage = "LAN connection unavailable. Reconnect to Windows PC first."
            )
            return false
        }

        ensureSseListenerStarted()

        _transportState.value = VoiceTransportState.SENDING
        _aiResponseState.value = VoiceAiResponseState(
            status = VoiceAiStatus.SENDING,
            activeRequestId = requestId,
            submittedUtterance = utteranceText
        )

        val payload = JSONObject().apply {
            put("v", 1)
            put("sessionId", sessionId ?: "")
            put("requestId", requestId)
            put("utterance", utteranceText)
        }.toString()

        val result = postJson(
            urlStr = "http://$host:$port/api/mobile/voice/submit",
            token = token,
            jsonBody = payload
        )

        return if (result.first in 200..299) {
            _transportState.value = VoiceTransportState.WAITING_FOR_WINDOWS
            _aiResponseState.update {
                if (it.activeRequestId == requestId && it.status == VoiceAiStatus.SENDING) {
                    it.copy(status = VoiceAiStatus.WAITING_FOR_WINDOWS)
                } else {
                    it
                }
            }
            true
        } else {
            val err = when (result.first) {
                401, 403 -> "Authentication expired or rejected by PC."
                else -> result.second.ifBlank { "Failed to send utterance to PC (HTTP ${result.first})." }
            }
            _transportState.value = VoiceTransportState.ERROR
            _aiResponseState.value = VoiceAiResponseState(
                status = VoiceAiStatus.ERROR,
                activeRequestId = requestId,
                submittedUtterance = utteranceText,
                errorMessage = err
            )
            false
        }
    }

    override suspend fun cancelAiRequest(requestId: String) {
        val (host, port, token) = currentLanCredentials() ?: return
        val payload = JSONObject().apply {
            put("v", 1)
            put("requestId", requestId)
        }.toString()
        postJson(
            urlStr = "http://$host:$port/api/mobile/voice/cancel",
            token = token,
            jsonBody = payload
        )
        _aiResponseState.update {
            if (it.activeRequestId == requestId) {
                it.copy(status = VoiceAiStatus.CANCELLED, errorMessage = "Cancelled by user.")
            } else {
                it
            }
        }
    }

    override fun resetAiResponse() {
        _aiResponseState.value = VoiceAiResponseState()
    }

    private suspend fun sendEventInternal(event: VoiceLanEvent) {
        val (host, port, token) = currentLanCredentials() ?: run {
            _transportState.value = VoiceTransportState.DISCONNECTED
            return
        }

        val json = serializeEvent(event)
        val (code, body) = postJson(
            urlStr = "http://$host:$port/api/mobile/voice/event",
            token = token,
            jsonBody = json
        )

        when {
            code in 200..299 -> {
                if (_aiResponseState.value.status == VoiceAiStatus.WAITING_FOR_WINDOWS) {
                    _transportState.value = VoiceTransportState.WAITING_FOR_WINDOWS
                } else {
                    _transportState.value = VoiceTransportState.CONNECTED
                }
            }
            code == 401 || code == 403 -> {
                Log.w(TAG, "Voice event rejected (HTTP $code)")
                _transportState.value = VoiceTransportState.ERROR
            }
            code < 0 -> {
                _transportState.value = VoiceTransportState.DISCONNECTED
            }
            else -> {
                Log.w(TAG, "Voice event HTTP $code: $body")
            }
        }
    }

    private fun ensureSseListenerStarted() {
        if (sseJob?.isActive == true) return
        sseJob = scope.launch(ioDispatcher) {
            while (isActive) {
                val creds = currentLanCredentials()
                if (creds == null) {
                    _transportState.value = VoiceTransportState.DISCONNECTED
                    delay(1500L)
                    continue
                }
                val (host, port, token) = creds
                runSseLoop(host, port, token)
                delay(1500L)
            }
        }
    }

    private fun runSseLoop(host: String, port: Int, token: String) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("http://$host:$port/api/mobile/voice/events").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 25_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "text/event-stream")
            }
            if (conn.responseCode !in 200..299) {
                if (conn.responseCode == 401 || conn.responseCode == 403) {
                    _transportState.value = VoiceTransportState.ERROR
                }
                return
            }

            _transportState.value = VoiceTransportState.CONNECTED
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                var currentEvent = ""
                val dataBuf = StringBuilder()
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                            dataBuf.append(line.removePrefix("data:").trim())
                        }
                        line.isEmpty() -> {
                            if (dataBuf.isNotEmpty()) {
                                handleSseEvent(currentEvent, dataBuf.toString())
                                currentEvent = ""
                                dataBuf.setLength(0)
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Reconnect handled by outer loop
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun handleSseEvent(eventName: String, dataJson: String) {
        val obj = runCatching { JSONObject(dataJson) }.getOrNull() ?: return
        val reqId = obj.optString("requestId", "")
        when (eventName) {
            "voice.ai.status" -> {
                _transportState.value = VoiceTransportState.WAITING_FOR_WINDOWS
                _aiResponseState.update {
                    if (it.activeRequestId == reqId) it.copy(status = VoiceAiStatus.WAITING_FOR_WINDOWS) else it
                }
            }
            "voice.ai.complete" -> {
                val responseText = obj.optString("responseText", "")
                _transportState.value = VoiceTransportState.CONNECTED
                _aiResponseState.update {
                    if (it.activeRequestId == reqId || it.activeRequestId == null) {
                        it.copy(
                            status = VoiceAiStatus.COMPLETED,
                            responseText = responseText,
                            errorMessage = null
                        )
                    } else {
                        it
                    }
                }
            }
            "voice.ai.error" -> {
                val cancelled = obj.optBoolean("cancelled", false)
                val err = obj.optString("error", "AI execution failed")
                _transportState.value = VoiceTransportState.CONNECTED
                _aiResponseState.update {
                    if (it.activeRequestId == reqId || it.activeRequestId == null) {
                        it.copy(
                            status = if (cancelled) VoiceAiStatus.CANCELLED else VoiceAiStatus.ERROR,
                            errorMessage = err
                        )
                    } else {
                        it
                    }
                }
            }
        }
    }

    private fun currentLanCredentials(): Triple<String, Int, String>? {
        if (connectionRepository.connectionState.value !is ConnectionState.Connected) return null
        val host = connectionRepository.activeHost?.takeIf { it.isNotBlank() } ?: return null
        val port = connectionRepository.activePort
        val token = connectionRepository.activeAuthToken?.takeIf { it.isNotBlank() } ?: return null
        return Triple(host, port, token)
    }

    private suspend fun postJson(urlStr: String, token: String, jsonBody: String): Pair<Int, String> =
        withContext(ioDispatcher) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(jsonBody)
                    writer.flush()
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val resp = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                code to resp
            } catch (t: Throwable) {
                -1 to (t.message ?: "Network error")
            } finally {
                runCatching { conn?.disconnect() }
            }
        }

    private fun serializeEvent(event: VoiceLanEvent): String {
        val obj = JSONObject()
        obj.put("v", event.version)
        obj.put("sessionId", event.sessionId)
        obj.put("seq", event.seq)
        obj.put("timestampMs", event.timestampMs)

        when (event) {
            is VoiceLanEvent.SessionStarted -> {
                obj.put("type", "voice.session.start")
                obj.put("engine", event.engine)
                if (event.language != null) obj.put("language", event.language)
            }
            is VoiceLanEvent.TranscriptPartial -> {
                obj.put("type", "voice.transcript.partial")
                obj.put("segmentIndex", event.segmentIndex)
                obj.put("text", event.text)
                if (event.language != null) obj.put("language", event.language)
            }
            is VoiceLanEvent.TranscriptFinal -> {
                obj.put("type", "voice.transcript.final")
                obj.put("segmentIndex", event.segmentIndex)
                obj.put("text", event.text)
                if (event.language != null) obj.put("language", event.language)
            }
            is VoiceLanEvent.SessionStatus -> {
                obj.put("type", "voice.session.status")
                obj.put("status", event.state.name)
                if (event.reason != null) obj.put("reason", event.reason)
            }
            is VoiceLanEvent.SessionStopped -> {
                obj.put("type", "voice.session.stop")
                obj.put("reason", event.reason)
            }
        }
        return obj.toString()
    }
}
