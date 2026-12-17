package com.pratyush.orbitmobile.core.voice

import com.pratyush.orbitmobile.domain.model.NoOpVoiceLanTransport
import com.pratyush.orbitmobile.domain.model.VoiceLanEvent
import com.pratyush.orbitmobile.domain.model.VoiceLanTransport
import com.pratyush.orbitmobile.domain.model.VoiceLanguageMode
import com.pratyush.orbitmobile.domain.model.VoiceRecognitionCapabilities
import com.pratyush.orbitmobile.domain.model.VoiceRecognitionEngine
import com.pratyush.orbitmobile.domain.model.VoiceSessionSnapshot
import com.pratyush.orbitmobile.domain.model.VoiceSessionState
import com.pratyush.orbitmobile.domain.model.VoiceTranscriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Application-scoped controller coordinating [VoiceRecognitionManager] state,
 * transcript accumulation, and [VoiceSessionService] lifecycle.
 *
 * Surviving Activity recreation and configuration changes ensures seamless
 * reconnection when the user rotates, folds, or reopens the Live Voice screen.
 */
class VoiceSessionController(
    private val recognitionManager: VoiceRecognitionManager,
    private val lanTransport: VoiceLanTransport = NoOpVoiceLanTransport(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val _snapshot = MutableStateFlow(VoiceSessionSnapshot())
    val snapshot: StateFlow<VoiceSessionSnapshot> = _snapshot.asStateFlow()

    val transportState: StateFlow<com.pratyush.orbitmobile.domain.model.VoiceTransportState> =
        lanTransport.transportState
    val aiResponseState: StateFlow<com.pratyush.orbitmobile.domain.model.VoiceAiResponseState> =
        lanTransport.aiResponseState

    private val seqCounter = AtomicLong(0L)
    private var segmentIndexCounter = 0
    private var lastSubmittedNormalizedUtterance: String? = null
    private var activeSessionIdForSubmit: String? = null

    suspend fun refreshCapabilities(): VoiceRecognitionCapabilities {
        val mode = _snapshot.value.settings.languageMode
        val caps = recognitionManager.inspectCapabilities(mode)
        _snapshot.update { current ->
            val resolvedEngine = resolveEngine(
                preferred = current.settings.preferredEngine,
                allowFallback = current.settings.allowSystemFallback,
                caps = caps
            ) ?: current.activeEngine
            current.copy(
                capabilities = caps,
                activeEngine = resolvedEngine
            )
        }
        return caps
    }

    fun setLanguageMode(mode: VoiceLanguageMode) {
        _snapshot.update { current ->
            current.copy(settings = current.settings.copy(languageMode = mode))
        }
    }

    fun setUseSystemFallback(allow: Boolean) {
        _snapshot.update { current ->
            val preferred = if (allow) VoiceRecognitionEngine.SYSTEM else VoiceRecognitionEngine.ON_DEVICE
            current.copy(
                settings = current.settings.copy(
                    preferredEngine = preferred,
                    allowSystemFallback = allow
                ),
                activeEngine = preferred,
                errorMessage = if (current.state == VoiceSessionState.ERROR) null else current.errorMessage,
                state = if (current.state == VoiceSessionState.ERROR) VoiceSessionState.IDLE else current.state
            )
        }
    }

    fun clearTranscript() {
        _snapshot.update { current ->
            if (current.state.isActive) return@update current
            lastSubmittedNormalizedUtterance = null
            current.copy(
                committedSegments = emptyList(),
                partialText = "",
                statusMessage = null
            )
        }
    }

    fun submitAccumulatedUtterance() {
        val current = _snapshot.value
        val utterance = current.committedSegments
            .joinToString(" ") { it.text.trim() }
            .trim()
        if (utterance.isEmpty()) return

        val normalized = utterance.replace(Regex("\\s+"), " ").lowercase()
        val aiStatus = aiResponseState.value.status
        if (aiStatus == com.pratyush.orbitmobile.domain.model.VoiceAiStatus.SENDING ||
            aiStatus == com.pratyush.orbitmobile.domain.model.VoiceAiStatus.WAITING_FOR_WINDOWS
        ) {
            return
        }
        if (normalized == lastSubmittedNormalizedUtterance) {
            return
        }

        lastSubmittedNormalizedUtterance = normalized
        val requestId = UUID.randomUUID().toString()
        val sessionId = current.sessionId ?: activeSessionIdForSubmit

        scope.launch {
            lanTransport.submitUtterance(
                sessionId = sessionId,
                requestId = requestId,
                utteranceText = utterance
            )
        }
    }

    fun cancelAiRequest() {
        val reqId = aiResponseState.value.activeRequestId ?: return
        scope.launch {
            lanTransport.cancelAiRequest(reqId)
        }
    }

    fun resetAiResponse() {
        lanTransport.resetAiResponse()
    }

    fun dismissError() {
        _snapshot.update { current ->
            if (current.state == VoiceSessionState.ERROR) {
                current.copy(state = VoiceSessionState.IDLE, errorMessage = null, statusMessage = null)
            } else {
                current
            }
        }
    }

    fun onConnecting() {
        if (_snapshot.value.state.isActive) return
        _snapshot.update {
            it.copy(
                state = VoiceSessionState.CONNECTING,
                statusMessage = "Starting voice service...",
                errorMessage = null,
                showOppoBatteryTip = false
            )
        }
    }

    /**
     * Starts speech recognition for a newly started foreground voice session.
     * Enforces single active session and checks on-device vs explicit system fallback.
     */
    fun beginRecognitionSession() {
        val current = _snapshot.value
        if (current.state == VoiceSessionState.LISTENING ||
            current.state == VoiceSessionState.STARTING ||
            current.state == VoiceSessionState.RECOGNIZER_RESTARTING
        ) {
            return
        }

        scope.launch {
            val caps = recognitionManager.inspectCapabilities(current.settings.languageMode)
            val engine = resolveEngine(
                preferred = current.settings.preferredEngine,
                allowFallback = current.settings.allowSystemFallback,
                caps = caps
            )

            if (engine == null) {
                val msg = if (!caps.isSystemRecognitionAvailable && !caps.isOnDeviceRecognitionAvailable) {
                    "No speech recognition service is installed on this device."
                } else {
                    "On-device offline recognition is unavailable on this device. Enable System Recognizer fallback below to continue (may use cloud)."
                }
                _snapshot.update {
                    it.copy(
                        capabilities = caps,
                        state = VoiceSessionState.ERROR,
                        errorMessage = msg,
                        statusMessage = null
                    )
                }
                return@launch
            }

            val newSessionId = UUID.randomUUID().toString()
            activeSessionIdForSubmit = newSessionId
            seqCounter.set(0L)
            segmentIndexCounter = current.committedSegments.size

            _snapshot.update {
                it.copy(
                    sessionId = newSessionId,
                    state = VoiceSessionState.STARTING,
                    capabilities = caps,
                    activeEngine = engine,
                    partialText = "",
                    statusMessage = "Initializing ${engine.displayName}...",
                    errorMessage = null,
                    showOppoBatteryTip = false
                )
            }

            emitLanEvent(
                VoiceLanEvent.SessionStarted(
                    sessionId = newSessionId,
                    seq = seqCounter.incrementAndGet(),
                    timestampMs = timeProvider(),
                    engine = engine.name,
                    language = current.settings.languageMode.localeTag
                )
            )

            recognitionManager.start(
                engine = engine,
                languageMode = current.settings.languageMode,
                listener = createManagerListener(newSessionId)
            )
        }
    }

    fun pauseForInterruption(reason: String, showOppoBatteryTip: Boolean = false) {
        recognitionManager.pauseForInterruption(reason, showOppoBatteryTip)
    }

    fun resumeFromInterruption() {
        recognitionManager.resumeFromInterruption()
    }

    fun onLanAvailabilityChanged(isLanConnected: Boolean) {
        val state = _snapshot.value.state
        if (!isLanConnected && state.isActive) {
            stopSession(reason = "LAN connection lost")
        }
    }

    /**
     * Idempotent stop: immediately releases recognizer and clears transient partial state.
     */
    fun stopSession(reason: String? = null) {
        val current = _snapshot.value
        if (current.state == VoiceSessionState.IDLE || current.state == VoiceSessionState.STOPPING) {
            recognitionManager.stop()
            return
        }

        val activeSessionId = current.sessionId
        _snapshot.update {
            it.copy(
                state = VoiceSessionState.STOPPING,
                partialText = "",
                statusMessage = reason ?: "Stopping microphone..."
            )
        }

        recognitionManager.stop()

        if (activeSessionId != null) {
            emitLanEvent(
                VoiceLanEvent.SessionStopped(
                    sessionId = activeSessionId,
                    seq = seqCounter.incrementAndGet(),
                    timestampMs = timeProvider(),
                    reason = reason ?: "user_stop"
                )
            )
        }

        _snapshot.update {
            it.copy(
                sessionId = null,
                state = VoiceSessionState.IDLE,
                partialText = "",
                statusMessage = reason,
                errorMessage = if (reason != null && it.state == VoiceSessionState.ERROR) it.errorMessage else null
            )
        }
    }

    fun failSession(message: String) {
        recognitionManager.stop()
        _snapshot.update {
            it.copy(
                sessionId = null,
                state = VoiceSessionState.ERROR,
                partialText = "",
                statusMessage = null,
                errorMessage = message
            )
        }
    }

    private fun resolveEngine(
        preferred: VoiceRecognitionEngine,
        allowFallback: Boolean,
        caps: VoiceRecognitionCapabilities
    ): VoiceRecognitionEngine? {
        return when {
            preferred == VoiceRecognitionEngine.ON_DEVICE && caps.isOnDeviceRecognitionAvailable ->
                VoiceRecognitionEngine.ON_DEVICE
            allowFallback && caps.isSystemRecognitionAvailable ->
                VoiceRecognitionEngine.SYSTEM
            else -> null
        }
    }

    private fun createManagerListener(sessionId: String): VoiceRecognitionManager.Listener {
        return object : VoiceRecognitionManager.Listener {
            override fun onStateReady() {
                _snapshot.update { current ->
                    if (current.sessionId != sessionId) return@update current
                    current.copy(
                        state = VoiceSessionState.LISTENING,
                        statusMessage = "Listening continuously...",
                        errorMessage = null
                    )
                }
            }

            override fun onRestarting(reason: String) {
                _snapshot.update { current ->
                    if (current.sessionId != sessionId || current.state == VoiceSessionState.STOPPING) {
                        return@update current
                    }
                    current.copy(
                        state = VoiceSessionState.RECOGNIZER_RESTARTING,
                        statusMessage = reason
                    )
                }
            }

            override fun onPartialTranscript(text: String) {
                _snapshot.update { current ->
                    if (current.sessionId != sessionId) return@update current
                    current.copy(partialText = text)
                }
                emitLanEvent(
                    VoiceLanEvent.TranscriptPartial(
                        sessionId = sessionId,
                        seq = seqCounter.incrementAndGet(),
                        timestampMs = timeProvider(),
                        segmentIndex = segmentIndexCounter,
                        text = text,
                        language = _snapshot.value.settings.languageMode.localeTag
                    )
                )
            }

            override fun onFinalSegment(text: String, language: String?) {
                val segIdx = segmentIndexCounter++
                val timestamp = timeProvider()
                val newSegment = VoiceTranscriptSegment(
                    id = timestamp * 1000L + segIdx,
                    segmentIndex = segIdx,
                    text = text,
                    timestampMs = timestamp,
                    language = language
                )
                _snapshot.update { current ->
                    if (current.sessionId != sessionId) return@update current
                    current.copy(
                        committedSegments = current.committedSegments + newSegment,
                        partialText = ""
                    )
                }
                emitLanEvent(
                    VoiceLanEvent.TranscriptFinal(
                        sessionId = sessionId,
                        seq = seqCounter.incrementAndGet(),
                        timestampMs = timestamp,
                        segmentIndex = segIdx,
                        text = text,
                        language = language
                    )
                )
            }

            override fun onInterrupted(reason: String, showOppoBatteryTip: Boolean) {
                _snapshot.update { current ->
                    if (current.sessionId != sessionId) return@update current
                    current.copy(
                        state = VoiceSessionState.INTERRUPTED,
                        partialText = "",
                        statusMessage = reason,
                        showOppoBatteryTip = current.showOppoBatteryTip || showOppoBatteryTip
                    )
                }
            }

            override fun onFatalError(message: String) {
                _snapshot.update { current ->
                    if (current.sessionId != sessionId) return@update current
                    current.copy(
                        sessionId = null,
                        state = VoiceSessionState.ERROR,
                        partialText = "",
                        statusMessage = null,
                        errorMessage = message
                    )
                }
            }

            override fun onStopped() {
                _snapshot.update { current ->
                    if (current.sessionId != sessionId) return@update current
                    current.copy(
                        sessionId = null,
                        state = VoiceSessionState.IDLE,
                        partialText = ""
                    )
                }
            }
        }
    }

    private fun emitLanEvent(event: VoiceLanEvent) {
        scope.launch {
            lanTransport.emit(event)
        }
    }
}
