package com.pratyush.orbitmobile.domain.model

/**
 * Lifecycle states for a continuous Android voice transcription session.
 */
enum class VoiceSessionState {
    IDLE,
    CONNECTING,
    STARTING,
    LISTENING,
    RECOGNIZER_RESTARTING,
    INTERRUPTED,
    STOPPING,
    ERROR;

    val isActive: Boolean
        get() = this == CONNECTING ||
            this == STARTING ||
            this == LISTENING ||
            this == RECOGNIZER_RESTARTING ||
            this == INTERRUPTED
}

/**
 * Language mode exposed in the Live Voice UI.
 */
enum class VoiceLanguageMode(
    val displayName: String,
    val localeTag: String?
) {
    AUTO("Auto", null),
    ENGLISH("English", "en-IN"),
    HINDI("Hindi", "hi-IN")
}

/**
 * Underlying Android speech recognition engine selection.
 */
enum class VoiceRecognitionEngine(
    val displayName: String,
    val isOfflineGuaranteed: Boolean
) {
    ON_DEVICE("On-Device (Offline)", true),
    SYSTEM("System Recognizer (May use cloud)", false)
}

/**
 * Immutable finalized transcript segment committed to the session transcript.
 */
data class VoiceTranscriptSegment(
    val id: Long,
    val segmentIndex: Int,
    val text: String,
    val timestampMs: Long,
    val language: String? = null
)

/**
 * User-configurable recognition settings for a Live Voice session.
 */
data class VoiceRecognitionSettings(
    val languageMode: VoiceLanguageMode = VoiceLanguageMode.AUTO,
    val preferredEngine: VoiceRecognitionEngine = VoiceRecognitionEngine.ON_DEVICE,
    val allowSystemFallback: Boolean = false
)

/**
 * Inspected capabilities of the installed Android speech recognition provider(s).
 */
data class VoiceRecognitionCapabilities(
    val isSystemRecognitionAvailable: Boolean = false,
    val isOnDeviceRecognitionAvailable: Boolean = false,
    val onDeviceSupportedLanguages: Set<String> = emptySet(),
    val supportsEnglishIndiaOnDevice: Boolean = false,
    val supportsHindiIndiaOnDevice: Boolean = false,
    val supportsSegmentedSession: Boolean = false,
    val supportsLanguageDetection: Boolean = false,
    val capabilitySummary: String = "Checking speech recognition capabilities..."
)

/**
 * Snapshot of the active or most recent voice session shared between [VoiceSessionService] and UI.
 */
data class VoiceSessionSnapshot(
    val sessionId: String? = null,
    val state: VoiceSessionState = VoiceSessionState.IDLE,
    val committedSegments: List<VoiceTranscriptSegment> = emptyList(),
    val partialText: String = "",
    val settings: VoiceRecognitionSettings = VoiceRecognitionSettings(),
    val activeEngine: VoiceRecognitionEngine = VoiceRecognitionEngine.ON_DEVICE,
    val capabilities: VoiceRecognitionCapabilities = VoiceRecognitionCapabilities(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val showOppoBatteryTip: Boolean = false
)

/**
 * Phase 2 LAN-only voice event contract prepared for future MobileLanServer integration.
 * No raw audio is ever included; only structured text and session lifecycle metadata.
 */
sealed interface VoiceLanEvent {
    val version: Int get() = 1
    val sessionId: String
    val seq: Long
    val timestampMs: Long

    data class SessionStarted(
        override val sessionId: String,
        override val seq: Long,
        override val timestampMs: Long,
        val engine: String,
        val language: String?
    ) : VoiceLanEvent

    data class TranscriptPartial(
        override val sessionId: String,
        override val seq: Long,
        override val timestampMs: Long,
        val segmentIndex: Int,
        val text: String,
        val language: String?
    ) : VoiceLanEvent

    data class TranscriptFinal(
        override val sessionId: String,
        override val seq: Long,
        override val timestampMs: Long,
        val segmentIndex: Int,
        val text: String,
        val language: String?
    ) : VoiceLanEvent

    data class SessionStatus(
        override val sessionId: String,
        override val seq: Long,
        override val timestampMs: Long,
        val state: VoiceSessionState,
        val reason: String? = null
    ) : VoiceLanEvent

    data class SessionStopped(
        override val sessionId: String,
        override val seq: Long,
        override val timestampMs: Long,
        val reason: String
    ) : VoiceLanEvent
}

/**
 * Transport connection state for LAN-only voice event delivery.
 */
enum class VoiceTransportState {
    DISCONNECTED,
    CONNECTED,
    SENDING,
    WAITING_FOR_WINDOWS,
    ERROR
}

/**
 * Lifecycle state for an explicitly submitted Antigravity AI request.
 * Independent of the microphone recording lifecycle.
 */
enum class VoiceAiStatus {
    IDLE,
    SENDING,
    WAITING_FOR_WINDOWS,
    COMPLETED,
    ERROR,
    CANCELLED
}

data class VoiceAiResponseState(
    val status: VoiceAiStatus = VoiceAiStatus.IDLE,
    val activeRequestId: String? = null,
    val submittedUtterance: String? = null,
    val responseText: String? = null,
    val errorMessage: String? = null
)

/**
 * Phase 2 transport abstraction for emitting [VoiceLanEvent]s over LAN only.
 */
interface VoiceLanTransport {
    val transportState: kotlinx.coroutines.flow.StateFlow<VoiceTransportState>
    val aiResponseState: kotlinx.coroutines.flow.StateFlow<VoiceAiResponseState>
    suspend fun emit(event: VoiceLanEvent)
    suspend fun submitUtterance(sessionId: String?, requestId: String, utteranceText: String): Boolean
    suspend fun cancelAiRequest(requestId: String)
    fun resetAiResponse()
}

class NoOpVoiceLanTransport : VoiceLanTransport {
    override val transportState = kotlinx.coroutines.flow.MutableStateFlow(VoiceTransportState.DISCONNECTED)
    override val aiResponseState = kotlinx.coroutines.flow.MutableStateFlow(VoiceAiResponseState())
    override suspend fun emit(event: VoiceLanEvent) {}
    override suspend fun submitUtterance(sessionId: String?, requestId: String, utteranceText: String): Boolean = false
    override suspend fun cancelAiRequest(requestId: String) {}
    override fun resetAiResponse() {
        aiResponseState.value = VoiceAiResponseState()
    }
}
