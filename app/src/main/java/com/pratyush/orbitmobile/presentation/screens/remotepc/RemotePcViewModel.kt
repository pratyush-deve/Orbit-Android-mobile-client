package com.pratyush.orbitmobile.presentation.screens.remotepc

import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pratyush.orbitmobile.core.common.OrbitResult
import com.pratyush.orbitmobile.data.remote.RemoteDataSource
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcInputClient
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcKeyAction
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcModifier
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcMouseAction
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcMouseButton
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcStreamClient
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcVirtualKeys
import com.pratyush.orbitmobile.domain.repository.ConnectionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

enum class RemotePcConnectionStatus {
    CONNECTING,
    STREAMING,
    RECONNECTING,
    DISCONNECTING,
    ERROR,
    DISCONNECTED
}

data class RemotePcUiState(
    val status: RemotePcConnectionStatus = RemotePcConnectionStatus.CONNECTING,
    val width: Int = 1920,
    val height: Int = 1080,
    val targetFps: Int = 30,
    val measuredFps: Int = 0,
    val hardwareAccelerated: Boolean = true,
    val inputReady: Boolean = false,
    val showKeyboard: Boolean = false,
    val showFloatingTrackpad: Boolean = false,
    val activeModifiers: Int = RemotePcModifier.NONE,
    val feedbackLabel: String? = null,
    val statusMessage: String = "Starting Remote PC session...",
    val errorMessage: String? = null
)

class RemotePcViewModel(
    private val remoteDataSource: RemoteDataSource,
    private val connectionRepository: ConnectionRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(RemotePcUiState())
    val uiState: StateFlow<RemotePcUiState> = _uiState.asStateFlow()

    private val decoder = RemotePcDecoder()
    @Volatile
    private var streamClient: RemotePcStreamClient? = null
    @Volatile
    private var inputClient: RemotePcInputClient? = null
    @Volatile
    private var activeSurface: Surface? = null
    private var sessionJob: Job? = null
    private var feedbackJob: Job? = null
    private val intentionallyDisconnected = AtomicBoolean(false)

    val touchController: RemotePcTouchController by lazy {
        RemotePcTouchController(
            sink = InputClientGestureSink(
                inputClient = ensureInputClient(),
                onFeedback = { label -> showFeedback(label) }
            ),
            scope = viewModelScope
        )
    }

    init {
        startSession()
    }

    private fun ensureInputClient(): RemotePcInputClient {
        val existing = inputClient
        if (existing != null) return existing
        val created = RemotePcInputClient { typeCode, payload ->
            streamClient?.sendControlPacket(typeCode, payload) ?: false
        }
        inputClient = created
        return created
    }

    fun onSurfaceAvailable(surface: Surface) {
        activeSurface = surface
        val state = _uiState.value
        if (state.width >= 16 && state.height >= 16 && !decoder.isConfiguredFor(state.width, state.height)) {
            runCatching { decoder.configure(surface, state.width, state.height) }
        }
    }

    fun onSurfaceDestroyed() {
        activeSurface = null
        decoder.release()
    }

    fun toggleKeyboard() {
        _uiState.update { it.copy(showKeyboard = !it.showKeyboard) }
    }

    fun setKeyboardVisible(visible: Boolean) {
        _uiState.update { it.copy(showKeyboard = visible) }
    }

    fun toggleFloatingTrackpad() {
        val next = !_uiState.value.showFloatingTrackpad
        if (!next) {
            inputClient?.sendReleaseAll()
        }
        _uiState.update { it.copy(showFloatingTrackpad = next) }
    }

    fun setFloatingTrackpadVisible(visible: Boolean) {
        if (!visible) {
            inputClient?.sendReleaseAll()
        }
        _uiState.update { it.copy(showFloatingTrackpad = visible) }
    }

    fun sendRelativeMove(dx: Int, dy: Int) {
        inputClient?.sendMouseMoveRelative(dx, dy)
    }

    fun sendRelativeClick(button: RemotePcMouseButton) {
        inputClient?.sendMouseButtonAtCurrentPosition(button, RemotePcMouseAction.CLICK)
        showFeedback(if (button == RemotePcMouseButton.RIGHT) "Right Click" else "Left Click")
    }

    fun sendTrackpadScroll(dx: Int, dy: Int) {
        inputClient?.sendScroll(dx, dy)
    }

    fun toggleModifier(modifierFlag: Int) {
        val next = _uiState.value.activeModifiers xor modifierFlag
        _uiState.update { it.copy(activeModifiers = next) }
        val vk = when (modifierFlag) {
            RemotePcModifier.CTRL -> RemotePcVirtualKeys.VK_CONTROL
            RemotePcModifier.ALT -> RemotePcVirtualKeys.VK_MENU
            RemotePcModifier.SHIFT -> RemotePcVirtualKeys.VK_SHIFT
            RemotePcModifier.WIN -> RemotePcVirtualKeys.VK_LWIN
            else -> 0
        }
        if (vk != 0) {
            val isDown = (next and modifierFlag) != 0
            inputClient?.sendKeyEvent(
                if (isDown) RemotePcKeyAction.DOWN else RemotePcKeyAction.UP,
                vk,
                RemotePcModifier.NONE
            )
        }
    }

    fun sendShortcut(vkCode: Int, modifiers: Int, label: String) {
        inputClient?.sendKeyEvent(RemotePcKeyAction.PRESS, vkCode, modifiers)
        showFeedback(label)
    }

    fun sendSpecialKey(vkCode: Int, label: String? = null) {
        val mods = _uiState.value.activeModifiers
        inputClient?.sendKeyEvent(RemotePcKeyAction.PRESS, vkCode, mods)
        if (label != null) showFeedback(label)
    }

    fun sendTypedText(text: String) {
        if (text.isEmpty()) return
        val mods = _uiState.value.activeModifiers
        if (mods != RemotePcModifier.NONE && text.length == 1) {
            val ch = text[0].uppercaseChar()
            val vk = when (ch) {
                in 'A'..'Z' -> ch.code
                in '0'..'9' -> ch.code
                ' ' -> RemotePcVirtualKeys.VK_SPACE
                else -> 0
            }
            if (vk != 0) {
                inputClient?.sendKeyEvent(RemotePcKeyAction.PRESS, vk, mods)
                showFeedback("Key $ch")
                return
            }
        }
        inputClient?.sendTextInput(text)
    }

    private fun showFeedback(label: String) {
        _uiState.update { it.copy(feedbackLabel = label) }
        feedbackJob?.cancel()
        feedbackJob = viewModelScope.launch {
            delay(900L)
            _uiState.update { it.copy(feedbackLabel = null) }
        }
    }

    fun startSession() {
        sessionJob?.cancel()
        inputClient?.stop()
        streamClient?.disconnect()
        intentionallyDisconnected.set(false)

        sessionJob = viewModelScope.launch {
            val host = connectionRepository.activeHost
            val port = connectionRepository.activePort
            val authToken = connectionRepository.activeAuthToken

            if (host.isNullOrBlank() || authToken.isNullOrBlank()) {
                _uiState.update {
                    it.copy(
                        status = RemotePcConnectionStatus.ERROR,
                        inputReady = false,
                        errorMessage = "Connect to your Windows PC over LAN first."
                    )
                }
                return@launch
            }

            _uiState.update {
                it.copy(
                    status = RemotePcConnectionStatus.CONNECTING,
                    inputReady = false,
                    statusMessage = "Starting capture & encoder on PC...",
                    errorMessage = null
                )
            }

            when (val startRes = remoteDataSource.startRemotePcSession(host, port, authToken, "balanced")) {
                is OrbitResult.Loading -> Unit
                is OrbitResult.Error -> {
                    _uiState.update {
                        it.copy(
                            status = RemotePcConnectionStatus.ERROR,
                            inputReady = false,
                            errorMessage = startRes.exception.message ?: "Failed to start Remote PC on Windows"
                        )
                    }
                    return@launch
                }
                is OrbitResult.Success -> {
                    val info = startRes.data
                    _uiState.update {
                        it.copy(
                            width = info.width,
                            height = info.height,
                            targetFps = info.fps,
                            hardwareAccelerated = info.hardwareAccelerated,
                            statusMessage = "Connecting to video stream..."
                        )
                    }

                    val surface = activeSurface
                    if (surface != null) {
                        runCatching { decoder.configure(surface, info.width, info.height, info.codec) }
                    }

                    val client = RemotePcStreamClient()
                    streamClient = client
                    val input = ensureInputClient()

                    withContext(Dispatchers.IO) {
                        var frameCounter = 0
                        var windowStartMs = System.currentTimeMillis()

                        client.connectAndStream(
                            host = host,
                            port = info.streamPort,
                            authToken = authToken,
                            listener = object : RemotePcStreamClient.Listener {
                                override fun onAuthenticated(width: Int, height: Int, fps: Int, codec: String) {
                                    val currentSurface = activeSurface
                                    if (currentSurface != null && !decoder.isConfiguredFor(width, height)) {
                                        runCatching { decoder.configure(currentSurface, width, height, codec) }
                                    }
                                    input.start()
                                    _uiState.update {
                                        it.copy(
                                            status = RemotePcConnectionStatus.STREAMING,
                                            width = width,
                                            height = height,
                                            targetFps = fps,
                                            inputReady = true,
                                            statusMessage = "Live",
                                            errorMessage = null
                                        )
                                    }
                                }

                                override fun onVideoConfig(width: Int, height: Int, fps: Int) {
                                    val currentSurface = activeSurface
                                    if (currentSurface != null && !decoder.isConfiguredFor(width, height)) {
                                        runCatching { decoder.configure(currentSurface, width, height) }
                                    }
                                    _uiState.update {
                                        it.copy(width = width, height = height, targetFps = fps)
                                    }
                                }

                                override fun onVideoFrame(data: ByteArray, timestampHns: Long, isKeyFrame: Boolean) {
                                    val currentSurface = activeSurface
                                    val state = _uiState.value
                                    if (currentSurface != null &&
                                        state.width >= 16 &&
                                        state.height >= 16 &&
                                        !decoder.isConfiguredFor(state.width, state.height)
                                    ) {
                                        runCatching { decoder.configure(currentSurface, state.width, state.height) }
                                    }
                                    decoder.queueFrame(data, timestampHns, isKeyFrame)
                                    frameCounter++
                                    val now = System.currentTimeMillis()
                                    val elapsed = now - windowStartMs
                                    if (elapsed >= 1000L) {
                                        val fps = ((frameCounter * 1000L) / elapsed).toInt()
                                        frameCounter = 0
                                        windowStartMs = now
                                        _uiState.update { it.copy(measuredFps = fps) }
                                    }
                                }

                                override fun onDisconnected(reason: String?) {
                                    input.stop()
                                    if (!intentionallyDisconnected.get()) {
                                        _uiState.update {
                                            it.copy(
                                                status = RemotePcConnectionStatus.ERROR,
                                                inputReady = false,
                                                activeModifiers = RemotePcModifier.NONE,
                                                errorMessage = reason ?: "Stream disconnected"
                                            )
                                        }
                                    }
                                }

                                override fun onError(message: String) {
                                    input.stop()
                                    if (!intentionallyDisconnected.get()) {
                                        _uiState.update {
                                            it.copy(
                                                status = RemotePcConnectionStatus.ERROR,
                                                inputReady = false,
                                                activeModifiers = RemotePcModifier.NONE,
                                                errorMessage = message
                                            )
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    fun reconnect() {
        _uiState.update {
            it.copy(
                status = RemotePcConnectionStatus.RECONNECTING,
                statusMessage = "Reconnecting...",
                errorMessage = null
            )
        }
        startSession()
    }

    fun disconnectAndWait(onComplete: () -> Unit) {
        if (intentionallyDisconnected.getAndSet(true)) {
            onComplete()
            return
        }
        _uiState.update {
            it.copy(
                status = RemotePcConnectionStatus.DISCONNECTING,
                inputReady = false,
                showKeyboard = false,
                showFloatingTrackpad = false,
                activeModifiers = RemotePcModifier.NONE,
                statusMessage = "Disconnecting..."
            )
        }

        viewModelScope.launch {
            withContext(NonCancellable + Dispatchers.IO) {
                sessionJob?.cancel()
                runCatching { inputClient?.sendReleaseAll() }
                runCatching { inputClient?.stop() }
                runCatching { streamClient?.disconnect() }
                streamClient = null
                runCatching { decoder.release() }

                val host = connectionRepository.activeHost
                val port = connectionRepository.activePort
                val authToken = connectionRepository.activeAuthToken
                if (!host.isNullOrBlank() && !authToken.isNullOrBlank()) {
                    kotlinx.coroutines.withTimeoutOrNull(2500L) {
                        remoteDataSource.stopRemotePcSession(host, port, authToken)
                    }
                }
            }
            _uiState.update {
                it.copy(
                    status = RemotePcConnectionStatus.DISCONNECTED,
                    statusMessage = "Disconnected"
                )
            }
            onComplete()
        }
    }

    fun disconnect() {
        if (intentionallyDisconnected.getAndSet(true)) return
        sessionJob?.cancel()
        inputClient?.sendReleaseAll()
        inputClient?.stop()
        streamClient?.disconnect()
        streamClient = null
        decoder.release()

        _uiState.update {
            it.copy(
                status = RemotePcConnectionStatus.DISCONNECTED,
                inputReady = false,
                showKeyboard = false,
                showFloatingTrackpad = false,
                activeModifiers = RemotePcModifier.NONE,
                statusMessage = "Disconnected"
            )
        }

        val host = connectionRepository.activeHost
        val port = connectionRepository.activePort
        val authToken = connectionRepository.activeAuthToken
        if (!host.isNullOrBlank() && !authToken.isNullOrBlank()) {
            viewModelScope.launch(NonCancellable + Dispatchers.IO) {
                remoteDataSource.stopRemotePcSession(host, port, authToken)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        disconnect()
    }
}
