package com.pratyush.orbitmobile.core.voice

import android.speech.SpeechRecognizer
import com.pratyush.orbitmobile.core.common.OrbitResult
import com.pratyush.orbitmobile.domain.model.ClipboardItem
import com.pratyush.orbitmobile.domain.model.ConnectionState
import com.pratyush.orbitmobile.domain.model.Device
import com.pratyush.orbitmobile.domain.model.VoiceAiResponseState
import com.pratyush.orbitmobile.domain.model.VoiceAiStatus
import com.pratyush.orbitmobile.domain.model.VoiceLanEvent
import com.pratyush.orbitmobile.domain.model.VoiceLanTransport
import com.pratyush.orbitmobile.domain.model.VoiceLanguageMode
import com.pratyush.orbitmobile.domain.model.VoiceRecognitionCapabilities
import com.pratyush.orbitmobile.domain.model.VoiceRecognitionEngine
import com.pratyush.orbitmobile.domain.model.VoiceSessionState
import com.pratyush.orbitmobile.domain.model.VoiceTransportState
import com.pratyush.orbitmobile.domain.repository.ConnectionRepository
import com.pratyush.orbitmobile.presentation.screens.voice.VoicePcConnectionStatus
import com.pratyush.orbitmobile.presentation.screens.voice.VoiceSessionViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionUnitTest {

    private class FakeRecognizerAdapter(
        var capabilities: VoiceRecognitionCapabilities = VoiceRecognitionCapabilities(
            isSystemRecognitionAvailable = true,
            isOnDeviceRecognitionAvailable = true,
            onDeviceSupportedLanguages = setOf("en-IN", "hi-IN"),
            supportsEnglishIndiaOnDevice = true,
            supportsHindiIndiaOnDevice = true,
            supportsSegmentedSession = true
        ),
        var startReturnValue: Boolean = true
    ) : RecognizerAdapter {
        var startCount = 0
        var stopCount = 0
        var destroyCount = 0
        var lastEngine: VoiceRecognitionEngine? = null
        var lastLanguageMode: VoiceLanguageMode? = null
        var currentCallbacks: VoiceRecognizerCallbacks? = null

        override suspend fun queryCapabilities(languageMode: VoiceLanguageMode): VoiceRecognitionCapabilities {
            return capabilities
        }

        override fun startListening(
            engine: VoiceRecognitionEngine,
            languageMode: VoiceLanguageMode,
            callbacks: VoiceRecognizerCallbacks
        ): Boolean {
            startCount++
            lastEngine = engine
            lastLanguageMode = languageMode
            currentCallbacks = callbacks
            return startReturnValue
        }

        override fun stopListening() {
            stopCount++
        }

        override fun destroy() {
            destroyCount++
        }
    }

    private fun createController(
        adapter: FakeRecognizerAdapter,
        cooldownMs: Long = 10L
    ): VoiceSessionController {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val manager = VoiceRecognitionManager(
            adapter = adapter,
            scope = scope,
            mainDispatcher = Dispatchers.Unconfined,
            normalRestartCooldownMs = cooldownMs,
            busyRestartCooldownMs = cooldownMs,
            transientErrorCooldownMs = cooldownMs,
            maxConsecutiveTransientErrors = 3
        )
        return VoiceSessionController(
            recognitionManager = manager,
            scope = scope
        )
    }

    @Test
    fun `state transitions from IDLE through CONNECTING STARTING LISTENING and STOPPING to IDLE`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter)

        assertEquals(VoiceSessionState.IDLE, controller.snapshot.value.state)

        controller.onConnecting()
        assertEquals(VoiceSessionState.CONNECTING, controller.snapshot.value.state)

        controller.beginRecognitionSession()
        assertEquals(VoiceSessionState.STARTING, controller.snapshot.value.state)
        assertNotNull(controller.snapshot.value.sessionId)

        adapter.currentCallbacks?.onReadyForSpeech()
        assertEquals(VoiceSessionState.LISTENING, controller.snapshot.value.state)

        controller.stopSession()
        assertEquals(VoiceSessionState.IDLE, controller.snapshot.value.state)
        assertNull(controller.snapshot.value.sessionId)
        assertEquals(1, adapter.stopCount)
        assertTrue(adapter.destroyCount >= 1)
    }

    @Test
    fun `partial transcription updates and final segment accumulation work cleanly`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter)

        controller.beginRecognitionSession()
        adapter.currentCallbacks?.onReadyForSpeech()

        adapter.currentCallbacks?.onPartialResult("open chrome")
        assertEquals("open chrome", controller.snapshot.value.partialText)
        assertTrue(controller.snapshot.value.committedSegments.isEmpty())

        adapter.currentCallbacks?.onSegmentResult("open chrome and search")
        assertEquals("", controller.snapshot.value.partialText)
        assertEquals(1, controller.snapshot.value.committedSegments.size)
        assertEquals("open chrome and search", controller.snapshot.value.committedSegments.first().text)
    }

    @Test
    fun `duplicate final segment across onSegmentResult and onFinalResult is prevented`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter)

        controller.beginRecognitionSession()
        adapter.currentCallbacks?.onReadyForSpeech()

        adapter.currentCallbacks?.onSegmentResult("hello orbit")
        adapter.currentCallbacks?.onFinalResult("Hello   Orbit")

        assertEquals(1, controller.snapshot.value.committedSegments.size)
        assertEquals("hello orbit", controller.snapshot.value.committedSegments.first().text)
    }

    @Test
    fun `ordinary silence and end of segmented session restart recognizer without clearing transcript`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter, cooldownMs = 15L)

        controller.beginRecognitionSession()
        adapter.currentCallbacks?.onReadyForSpeech()
        adapter.currentCallbacks?.onSegmentResult("first sentence")

        adapter.currentCallbacks?.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, false, "Silence")
        assertEquals(VoiceSessionState.RECOGNIZER_RESTARTING, controller.snapshot.value.state)

        delay(40L)
        assertEquals(2, adapter.startCount)
        adapter.currentCallbacks?.onReadyForSpeech()
        assertEquals(VoiceSessionState.LISTENING, controller.snapshot.value.state)
        assertEquals(1, controller.snapshot.value.committedSegments.size)

        adapter.currentCallbacks?.onEndOfSegmentedSession()
        delay(40L)
        assertEquals(3, adapter.startCount)
    }

    @Test
    fun `error recognizer busy triggers cooldown restart`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter, cooldownMs = 15L)

        controller.beginRecognitionSession()
        adapter.currentCallbacks?.onReadyForSpeech()
        adapter.currentCallbacks?.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY, false, "Busy")
        assertEquals(VoiceSessionState.RECOGNIZER_RESTARTING, controller.snapshot.value.state)

        delay(40L)
        assertEquals(2, adapter.startCount)
    }

    @Test
    fun `stop during recognizer restart cancels pending restart`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter, cooldownMs = 80L)

        controller.beginRecognitionSession()
        adapter.currentCallbacks?.onReadyForSpeech()
        adapter.currentCallbacks?.onError(SpeechRecognizer.ERROR_NO_MATCH, false, "No match")
        assertEquals(VoiceSessionState.RECOGNIZER_RESTARTING, controller.snapshot.value.state)

        controller.stopSession()
        assertEquals(VoiceSessionState.IDLE, controller.snapshot.value.state)

        delay(120L)
        // Must NOT have restarted after stopSession()
        assertEquals(1, adapter.startCount)
    }

    @Test
    fun `repeated stop calls are idempotent`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter)

        controller.beginRecognitionSession()
        adapter.currentCallbacks?.onReadyForSpeech()

        controller.stopSession()
        controller.stopSession()
        controller.stopSession()

        assertEquals(VoiceSessionState.IDLE, controller.snapshot.value.state)
        assertNull(controller.snapshot.value.sessionId)
    }

    @Test
    fun `on-device unavailable enters ERROR unless user opts into system fallback`() = runBlocking {
        val adapter = FakeRecognizerAdapter(
            capabilities = VoiceRecognitionCapabilities(
                isSystemRecognitionAvailable = true,
                isOnDeviceRecognitionAvailable = false
            )
        )
        val controller = createController(adapter)

        controller.beginRecognitionSession()
        assertEquals(VoiceSessionState.ERROR, controller.snapshot.value.state)
        assertTrue(controller.snapshot.value.errorMessage?.contains("System Recognizer") == true)
        assertEquals(0, adapter.startCount)

        controller.setUseSystemFallback(true)
        controller.beginRecognitionSession()
        assertEquals(1, adapter.startCount)
        assertEquals(VoiceRecognitionEngine.SYSTEM, adapter.lastEngine)
    }

    @Test
    fun `recognition unavailable fails gracefully`() = runBlocking {
        val adapter = FakeRecognizerAdapter(
            capabilities = VoiceRecognitionCapabilities(
                isSystemRecognitionAvailable = false,
                isOnDeviceRecognitionAvailable = false
            )
        )
        val controller = createController(adapter)

        controller.beginRecognitionSession()
        assertEquals(VoiceSessionState.ERROR, controller.snapshot.value.state)
        assertTrue(controller.snapshot.value.errorMessage?.contains("No speech recognition") == true)
    }

    @Test
    fun `fatal permission error and repeated audio errors transition to ERROR`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter, cooldownMs = 10L)

        controller.beginRecognitionSession()
        adapter.currentCallbacks?.onError(
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
            true,
            "Microphone permission is required."
        )
        assertEquals(VoiceSessionState.ERROR, controller.snapshot.value.state)

        // Repeated ERROR_AUDIO hits circuit breaker and enters ERROR
        controller.dismissError()
        controller.beginRecognitionSession()
        adapter.currentCallbacks?.onError(SpeechRecognizer.ERROR_AUDIO, false, "Audio error")
        delay(30L)
        adapter.currentCallbacks?.onError(SpeechRecognizer.ERROR_AUDIO, false, "Audio error")
        delay(30L)
        adapter.currentCallbacks?.onError(SpeechRecognizer.ERROR_AUDIO, false, "Audio error")
        assertEquals(VoiceSessionState.ERROR, controller.snapshot.value.state)
    }

    @Test
    fun `language selection updates settings and passes selected mode to recognizer`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter)

        controller.setLanguageMode(VoiceLanguageMode.HINDI)
        controller.beginRecognitionSession()

        assertEquals(VoiceLanguageMode.HINDI, adapter.lastLanguageMode)
        assertEquals(VoiceLanguageMode.HINDI, controller.snapshot.value.settings.languageMode)
    }

    @Test
    fun `activity recreation preserves active session and transcript via shared controller`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter)

        controller.beginRecognitionSession()
        adapter.currentCallbacks?.onReadyForSpeech()
        adapter.currentCallbacks?.onSegmentResult("remember this across rotation")

        // Simulate Activity recreation: controller survives, new observer reads existing snapshot
        val recreatedSnapshot = controller.snapshot.value
        assertEquals(VoiceSessionState.LISTENING, recreatedSnapshot.state)
        assertEquals(1, recreatedSnapshot.committedSegments.size)
        assertEquals("remember this across rotation", recreatedSnapshot.committedSegments.first().text)
    }

    @Test
    fun `permission denied and granted flows work via ViewModel with ConnectedLan`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val controller = createController(adapter)
        val fakeRepo = FakeConnectionRepository(
            ConnectionState.Connected(deviceId = "pc-1", deviceName = "Pratyush-PC", host = "192.168.1.10", port = 8765)
        )
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = VoiceSessionViewModel(
            connectionRepository = fakeRepo,
            firebasePresenceManager = null,
            remoteLinkStore = null,
            voiceSessionController = controller,
            scopeOverride = vmScope
        )

        delay(20L)
        assertEquals(VoicePcConnectionStatus.CONNECTED_LAN, vm.uiState.value.pcConnectionStatus)
        assertTrue(vm.uiState.value.canActivateMicrophone)

        var requestedPermission = false
        var startedService = false
        vm.onToggleMicrophone(
            hasAudioPermission = false,
            onRequestPermission = { requestedPermission = true },
            onStartService = { startedService = true },
            onStopService = {}
        )
        assertTrue(requestedPermission)
        assertFalse(startedService)

        vm.onPermissionDenied()
        assertEquals(VoiceSessionState.ERROR, controller.snapshot.value.state)

        vm.onPermissionGrantedAndStart { startedService = true }
        assertTrue(startedService)
        assertEquals(VoiceSessionState.CONNECTING, controller.snapshot.value.state)
    }

    @Test
    fun `explicit utterance submission prevents duplicates and stopping mic does not cancel AI request`() = runBlocking {
        val adapter = FakeRecognizerAdapter()
        val submittedTexts = mutableListOf<String>()
        val cancelledReqIds = mutableListOf<String>()
        val fakeTransport = object : VoiceLanTransport {
            override val transportState = MutableStateFlow(VoiceTransportState.CONNECTED)
            override val aiResponseState = MutableStateFlow(VoiceAiResponseState())
            override suspend fun emit(event: VoiceLanEvent) {}
            override suspend fun submitUtterance(sessionId: String?, requestId: String, utteranceText: String): Boolean {
                submittedTexts.add(utteranceText)
                aiResponseState.value = VoiceAiResponseState(
                    status = VoiceAiStatus.WAITING_FOR_WINDOWS,
                    activeRequestId = requestId,
                    submittedUtterance = utteranceText
                )
                return true
            }
            override suspend fun cancelAiRequest(requestId: String) {
                cancelledReqIds.add(requestId)
                aiResponseState.value = aiResponseState.value.copy(status = VoiceAiStatus.CANCELLED)
            }
            override fun resetAiResponse() {
                aiResponseState.value = VoiceAiResponseState()
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val manager = VoiceRecognitionManager(adapter = adapter, scope = scope, mainDispatcher = Dispatchers.Unconfined)
        val controller = VoiceSessionController(recognitionManager = manager, lanTransport = fakeTransport, scope = scope)

        controller.beginRecognitionSession()
        adapter.currentCallbacks?.onReadyForSpeech()
        adapter.currentCallbacks?.onSegmentResult("What application am I using?")

        // Stop mic BEFORE submitting or AFTER submitting: AI request must stay independent
        controller.submitAccumulatedUtterance()
        assertEquals(1, submittedTexts.size)
        assertEquals(VoiceAiStatus.WAITING_FOR_WINDOWS, controller.aiResponseState.value.status)

        // Stopping mic must NOT cancel the submitted AI request
        controller.stopSession()
        assertTrue(cancelledReqIds.isEmpty())
        assertEquals(VoiceAiStatus.WAITING_FOR_WINDOWS, controller.aiResponseState.value.status)

        // Duplicate submit of same utterance is prevented
        controller.submitAccumulatedUtterance()
        assertEquals(1, submittedTexts.size)

        // Explicit cancel cancels the AI request
        controller.cancelAiRequest()
        assertEquals(1, cancelledReqIds.size)
        assertEquals(VoiceAiStatus.CANCELLED, controller.aiResponseState.value.status)
    }

    private class FakeConnectionRepository(initialState: ConnectionState) : ConnectionRepository {
        override val connectionState: StateFlow<ConnectionState> = MutableStateFlow(initialState)
        override val activeAuthToken: String? = "token"
        override val activeHost: String? = "192.168.1.10"
        override val activePort: Int = 8765
        override val clipboardHistory: StateFlow<List<ClipboardItem>> = MutableStateFlow(emptyList())
        override suspend fun connectToDevice(device: Device) = OrbitResult.Success(Unit)
        override suspend fun connectManual(host: String, port: Int) = OrbitResult.Success(Unit)
        override suspend fun pairWithQr(qrRawPayload: String) = OrbitResult.Error(IllegalStateException("unused"))
        override suspend fun attemptReconnect() = OrbitResult.Success(Unit)
        override suspend fun disconnect() = OrbitResult.Success(Unit)
        override suspend fun sendPing() = OrbitResult.Success(1L)
        override suspend fun sendTelemetry(
            batteryPercent: Int, isCharging: Boolean, batteryStatusText: String,
            batteryHealth: String?, batteryTemperature: String?, chargeSource: String?,
            wifiConnected: Boolean, wifiSsid: String?, wifiFrequency: String?, wifiLinkSpeed: String?,
            bluetoothEnabled: Boolean, bluetoothConnected: Boolean, bluetoothStatusText: String,
            usedStorageGb: Double, totalStorageGb: Double, manufacturer: String?
        ) = OrbitResult.Success(Unit)
        override suspend fun sendClipboard(
            type: String, textContent: String?, urlContent: String?,
            imageBase64: String?, imageFileName: String?
        ) = OrbitResult.Success(Unit)
        override suspend fun updateClipboardSyncState(enabled: Boolean) = OrbitResult.Success(Unit)
        override suspend fun clearClipboardHistory() = OrbitResult.Success(Unit)
        override fun receiveIncomingClipboardFromWindows(
            id: String, type: String, content: String, timestamp: Long, origin: String
        ) {}
        override suspend fun refreshClipboardHistoryFromPc() = OrbitResult.Success(Unit)
    }
}
