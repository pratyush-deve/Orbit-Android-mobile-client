package com.pratyush.orbitmobile.presentation.screens.voice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pratyush.orbitmobile.core.firebase.FirebasePresenceManager
import com.pratyush.orbitmobile.core.firebase.RemoteLinkStore
import com.pratyush.orbitmobile.core.voice.VoiceSessionController
import com.pratyush.orbitmobile.domain.model.ConnectionState
import com.pratyush.orbitmobile.domain.model.EffectiveConnectionState
import com.pratyush.orbitmobile.domain.model.VoiceAiResponseState
import com.pratyush.orbitmobile.domain.model.VoiceLanguageMode
import com.pratyush.orbitmobile.domain.model.VoiceSessionSnapshot
import com.pratyush.orbitmobile.domain.model.VoiceSessionState
import com.pratyush.orbitmobile.domain.model.VoiceTransportState
import com.pratyush.orbitmobile.domain.model.resolveEffectiveConnectionState
import com.pratyush.orbitmobile.domain.repository.ConnectionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class VoicePcConnectionStatus {
    CONNECTED_LAN,
    CONNECTING,
    LAN_UNAVAILABLE,
    DISCONNECTED
}

data class VoiceCommandUiState(
    val pcConnectionStatus: VoicePcConnectionStatus = VoicePcConnectionStatus.DISCONNECTED,
    val pcDeviceName: String? = null,
    val connectionExplanation: String = "Connect to your Windows PC over local Wi-Fi to use Live Voice.",
    val session: VoiceSessionSnapshot = VoiceSessionSnapshot(),
    val transportState: VoiceTransportState = VoiceTransportState.DISCONNECTED,
    val aiResponse: VoiceAiResponseState = VoiceAiResponseState()
) {
    val canActivateMicrophone: Boolean
        get() = pcConnectionStatus == VoicePcConnectionStatus.CONNECTED_LAN
}

class VoiceSessionViewModel(
    private val connectionRepository: ConnectionRepository,
    private val firebasePresenceManager: FirebasePresenceManager?,
    private val remoteLinkStore: RemoteLinkStore?,
    private val voiceSessionController: VoiceSessionController,
    private val scopeOverride: CoroutineScope? = null
) : ViewModel() {

    private val activeScope: CoroutineScope
        get() = scopeOverride ?: viewModelScope

    private val _uiState = MutableStateFlow(VoiceCommandUiState())
    val uiState: StateFlow<VoiceCommandUiState> = _uiState.asStateFlow()

    init {
        activeScope.launch {
            voiceSessionController.refreshCapabilities()
        }

        val peerPresenceFlow = firebasePresenceManager?.peerPresence ?: MutableStateFlow(null)

        combine(
            connectionRepository.connectionState,
            peerPresenceFlow,
            voiceSessionController.snapshot,
            voiceSessionController.transportState,
            voiceSessionController.aiResponseState
        ) { lanState, peerPresence, sessionSnapshot, transportState, aiResponse ->
            val activeLink = remoteLinkStore?.loadLink()
            val effective = resolveEffectiveConnectionState(
                lanState = lanState,
                peerPresence = peerPresence,
                hasRemoteLink = activeLink != null,
                isReconnecting = lanState is ConnectionState.Connecting,
                fallbackDeviceName = peerPresence?.deviceName ?: "ORBIT Windows PC"
            )

            val (status, deviceName, explanation) = when (effective) {
                is EffectiveConnectionState.ConnectedLan -> Triple(
                    VoicePcConnectionStatus.CONNECTED_LAN,
                    effective.deviceName,
                    "LAN connected (${effective.host}). Ready for live voice."
                )
                is EffectiveConnectionState.Reconnecting -> Triple(
                    VoicePcConnectionStatus.CONNECTING,
                    effective.deviceName,
                    "Connecting to ${effective.deviceName} over LAN..."
                )
                is EffectiveConnectionState.ConnectedRemote -> Triple(
                    VoicePcConnectionStatus.LAN_UNAVAILABLE,
                    effective.deviceName,
                    "Connected via remote relay only. Live Voice requires a direct local Wi-Fi (LAN) connection."
                )
                is EffectiveConnectionState.TemporarilyUnavailable -> Triple(
                    VoicePcConnectionStatus.LAN_UNAVAILABLE,
                    effective.deviceName,
                    "LAN unavailable: ${effective.reason}. Live Voice does not fall back to cloud relay."
                )
                EffectiveConnectionState.Disconnected -> Triple(
                    VoicePcConnectionStatus.DISCONNECTED,
                    peerPresence?.deviceName,
                    "Disconnected. Pair or reconnect to your Windows PC on the same Wi-Fi network."
                )
            }

            voiceSessionController.onLanAvailabilityChanged(status == VoicePcConnectionStatus.CONNECTED_LAN)

            VoiceCommandUiState(
                pcConnectionStatus = status,
                pcDeviceName = deviceName,
                connectionExplanation = explanation,
                session = sessionSnapshot,
                transportState = transportState,
                aiResponse = aiResponse
            )
        }.onEach { next ->
            _uiState.update { next }
        }.launchIn(activeScope)
    }

    fun onToggleMicrophone(
        hasAudioPermission: Boolean,
        onRequestPermission: () -> Unit,
        onStartService: () -> Unit,
        onStopService: () -> Unit
    ) {
        val current = _uiState.value
        if (current.session.state.isActive) {
            voiceSessionController.stopSession()
            onStopService()
            return
        }

        if (!current.canActivateMicrophone) {
            return
        }

        if (!hasAudioPermission) {
            onRequestPermission()
            return
        }

        voiceSessionController.onConnecting()
        onStartService()
    }

    fun onPermissionGrantedAndStart(onStartService: () -> Unit) {
        if (!_uiState.value.canActivateMicrophone) return
        voiceSessionController.onConnecting()
        onStartService()
    }

    fun onPermissionDenied() {
        voiceSessionController.failSession(
            "Microphone permission is required for Voice Command PC. Please grant microphone access to continue."
        )
    }

    fun onSelectLanguageMode(mode: VoiceLanguageMode) {
        voiceSessionController.setLanguageMode(mode)
        activeScope.launch {
            voiceSessionController.refreshCapabilities()
        }
    }

    fun onToggleSystemFallback(allow: Boolean) {
        voiceSessionController.setUseSystemFallback(allow)
    }

    fun onClearTranscript() {
        voiceSessionController.clearTranscript()
    }

    fun onDismissError() {
        voiceSessionController.dismissError()
    }

    fun onSubmitUtterance() {
        if (!_uiState.value.canActivateMicrophone) return
        voiceSessionController.submitAccumulatedUtterance()
    }

    fun onCancelAiRequest() {
        voiceSessionController.cancelAiRequest()
    }

    fun onDismissAiResponse() {
        voiceSessionController.resetAiResponse()
    }
}
