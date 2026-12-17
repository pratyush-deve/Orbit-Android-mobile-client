package com.pratyush.orbitmobile.core.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.pratyush.orbitmobile.domain.model.VoiceLanguageMode
import com.pratyush.orbitmobile.domain.model.VoiceRecognitionCapabilities
import com.pratyush.orbitmobile.domain.model.VoiceRecognitionEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.resume

/**
 * Callbacks emitted by [RecognizerAdapter] back to [VoiceRecognitionManager].
 */
interface VoiceRecognizerCallbacks {
    fun onReadyForSpeech()
    fun onBeginningOfSpeech()
    fun onPartialResult(text: String)
    fun onSegmentResult(text: String)
    fun onEndOfSegmentedSession()
    fun onFinalResult(text: String)
    fun onError(errorCode: Int, isFatal: Boolean, message: String)
}

/**
 * Platform abstraction around Android [SpeechRecognizer] so continuous-listening
 * state transitions and restart logic can be thoroughly unit-tested on JVM.
 */
interface RecognizerAdapter {
    suspend fun queryCapabilities(languageMode: VoiceLanguageMode): VoiceRecognitionCapabilities
    fun startListening(
        engine: VoiceRecognitionEngine,
        languageMode: VoiceLanguageMode,
        callbacks: VoiceRecognizerCallbacks
    ): Boolean
    fun stopListening()
    fun resetRecognizer() {}
    fun destroy()
}

/**
 * Manages continuous speech recognition sessions, restart cooldowns, duplicate
 * suppression, and error recovery on top of [RecognizerAdapter].
 */
class VoiceRecognitionManager(
    private val adapter: RecognizerAdapter,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val normalRestartCooldownMs: Long = 200L,
    private val busyRestartCooldownMs: Long = 450L,
    private val transientErrorCooldownMs: Long = 1000L,
    private val maxConsecutiveTransientErrors: Int = 3
) {
    companion object {
        const val ERROR_RECOGNIZER_UNAVAILABLE = -1
    }

    interface Listener {
        fun onStateReady()
        fun onRestarting(reason: String)
        fun onPartialTranscript(text: String)
        fun onFinalSegment(text: String, language: String?)
        fun onInterrupted(reason: String, showOppoBatteryTip: Boolean)
        fun onFatalError(message: String)
        fun onStopped()
    }

    private var listener: Listener? = null
    private var activeEngine: VoiceRecognitionEngine = VoiceRecognitionEngine.ON_DEVICE
    private var activeLanguageMode: VoiceLanguageMode = VoiceLanguageMode.AUTO
    private var isSessionActive: Boolean = false
    private var isPausedForInterruption: Boolean = false
    private var restartJob: Job? = null
    private var consecutiveTransientErrors: Int = 0
    private var lastCommittedNormalized: String? = null
    private var emittedSegmentInCurrentCycle: Boolean = false

    suspend fun inspectCapabilities(languageMode: VoiceLanguageMode): VoiceRecognitionCapabilities {
        return adapter.queryCapabilities(languageMode)
    }

    fun start(
        engine: VoiceRecognitionEngine,
        languageMode: VoiceLanguageMode,
        listener: Listener
    ) {
        this.listener = listener
        this.activeEngine = engine
        this.activeLanguageMode = languageMode
        this.isSessionActive = true
        this.isPausedForInterruption = false
        this.consecutiveTransientErrors = 0
        this.lastCommittedNormalized = null
        this.emittedSegmentInCurrentCycle = false
        restartJob?.cancel()
        restartJob = null

        scope.launch(mainDispatcher) {
            if (!isSessionActive || isPausedForInterruption) return@launch
            beginRecognizerCycle()
        }
    }

    fun pauseForInterruption(reason: String, showOppoBatteryTip: Boolean = false) {
        if (!isSessionActive || isPausedForInterruption) return
        isPausedForInterruption = true
        restartJob?.cancel()
        restartJob = null
        scope.launch(mainDispatcher) {
            adapter.destroy()
            listener?.onInterrupted(reason, showOppoBatteryTip)
        }
    }

    fun resumeFromInterruption() {
        if (!isSessionActive || !isPausedForInterruption) return
        isPausedForInterruption = false
        consecutiveTransientErrors = 0
        scheduleRestart(normalRestartCooldownMs, "Resuming after interruption...")
    }

    fun stop() {
        val wasActive = isSessionActive
        isSessionActive = false
        isPausedForInterruption = false
        restartJob?.cancel()
        restartJob = null
        val currentListener = listener
        listener = null

        scope.launch(mainDispatcher) {
            adapter.stopListening()
            adapter.destroy()
            if (wasActive) {
                currentListener?.onStopped()
            }
        }
    }

    private fun beginRecognizerCycle() {
        if (!isSessionActive || isPausedForInterruption) return
        emittedSegmentInCurrentCycle = false
        val started = adapter.startListening(
            engine = activeEngine,
            languageMode = activeLanguageMode,
            callbacks = object : VoiceRecognizerCallbacks {
                override fun onReadyForSpeech() {
                    if (!isSessionActive || isPausedForInterruption) return
                    consecutiveTransientErrors = 0
                    listener?.onStateReady()
                }

                override fun onBeginningOfSpeech() {
                    if (!isSessionActive || isPausedForInterruption) return
                    consecutiveTransientErrors = 0
                }

                override fun onPartialResult(text: String) {
                    if (!isSessionActive || isPausedForInterruption) return
                    val trimmed = text.trim()
                    if (trimmed.isNotEmpty()) {
                        listener?.onPartialTranscript(trimmed)
                    }
                }

                override fun onSegmentResult(text: String) {
                    if (!isSessionActive || isPausedForInterruption) return
                    consecutiveTransientErrors = 0
                    val trimmed = text.trim()
                    if (trimmed.isNotEmpty()) {
                        emittedSegmentInCurrentCycle = true
                        commitFinalIfNew(trimmed)
                    }
                }

                override fun onEndOfSegmentedSession() {
                    if (!isSessionActive || isPausedForInterruption) return
                    scheduleRestart(normalRestartCooldownMs, "Continuing listening...")
                }

                override fun onFinalResult(text: String) {
                    if (!isSessionActive || isPausedForInterruption) return
                    consecutiveTransientErrors = 0
                    val trimmed = text.trim()
                    if (trimmed.isNotEmpty()) {
                        // Some providers repeat the final segment in onResults after onSegmentResults.
                        if (!emittedSegmentInCurrentCycle || !isDuplicateOfLast(trimmed)) {
                            commitFinalIfNew(trimmed)
                        }
                    }
                    scheduleRestart(normalRestartCooldownMs, "Refreshing recognizer...")
                }

                override fun onError(errorCode: Int, isFatal: Boolean, message: String) {
                    handleRecognizerError(errorCode, isFatal, message)
                }
            }
        )

        if (!started) {
            isSessionActive = false
            listener?.onFatalError("Speech recognition service could not be started.")
        }
    }

    private fun commitFinalIfNew(text: String) {
        if (isDuplicateOfLast(text)) return
        lastCommittedNormalized = normalize(text)
        listener?.onFinalSegment(text, activeLanguageMode.localeTag)
    }

    private fun isDuplicateOfLast(text: String): Boolean {
        val last = lastCommittedNormalized ?: return false
        return last == normalize(text)
    }

    private fun normalize(text: String): String =
        text.trim().replace(Regex("\\s+"), " ").lowercase()

    private fun handleRecognizerError(errorCode: Int, isFatal: Boolean, message: String) {
        if (!isSessionActive || isPausedForInterruption) return

        when (errorCode) {
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                // Ordinary silence or no-match must NOT stop the manual session.
                scheduleRestart(normalRestartCooldownMs, "Listening...")
            }

            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                consecutiveTransientErrors++
                if (consecutiveTransientErrors > maxConsecutiveTransientErrors) {
                    failSession("Speech recognizer stayed busy. Tap microphone to retry.")
                } else {
                    adapter.resetRecognizer()
                    scheduleRestart(busyRestartCooldownMs, "Recognizer busy, retrying...")
                }
            }

            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                failSession("Microphone permission was revoked or denied.")
            }

            ERROR_RECOGNIZER_UNAVAILABLE -> {
                failSession(message.ifBlank { "Speech recognition is unavailable on this device." })
            }

            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_AUDIO -> {
                consecutiveTransientErrors++
                if (isFatal || consecutiveTransientErrors >= maxConsecutiveTransientErrors) {
                    failSession(message)
                } else {
                    adapter.resetRecognizer()
                    scheduleRestart(transientErrorCooldownMs, "Recovering recognizer...")
                }
            }

            else -> {
                if (isFatal) {
                    failSession(message)
                } else {
                    consecutiveTransientErrors++
                    if (consecutiveTransientErrors >= maxConsecutiveTransientErrors) {
                        failSession(message)
                    } else {
                        scheduleRestart(transientErrorCooldownMs, "Reconnecting recognizer...")
                    }
                }
            }
        }
    }

    private fun scheduleRestart(cooldownMs: Long, reason: String) {
        if (!isSessionActive || isPausedForInterruption) return
        restartJob?.cancel()
        listener?.onRestarting(reason)
        restartJob = scope.launch(mainDispatcher) {
            // Avoid destroying and recreating the SpeechRecognizer IPC binding on routine restarts.
            // Reusing the existing instance reduces restart overhead and avoids unnecessary re-init cycles.
            delay(cooldownMs)
            if (isSessionActive && !isPausedForInterruption) {
                beginRecognizerCycle()
            }
        }
    }

    private fun failSession(message: String) {
        isSessionActive = false
        isPausedForInterruption = false
        restartJob?.cancel()
        restartJob = null
        val currentListener = listener
        listener = null
        scope.launch(mainDispatcher) {
            adapter.destroy()
            currentListener?.onFatalError(message)
        }
    }
}

/**
 * Real Android [SpeechRecognizer] implementation bound to the Main thread.
 */
class AndroidSpeechRecognizerAdapter(
    private val context: Context
) : RecognizerAdapter {

    companion object {
        private const val TAG = "OrbitVoiceRecognizer"
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var activeEngine: VoiceRecognitionEngine? = null

    override suspend fun queryCapabilities(languageMode: VoiceLanguageMode): VoiceRecognitionCapabilities {
        val systemAvailable = SpeechRecognizer.isRecognitionAvailable(appContext)
        val onDeviceAvailable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        } else {
            false
        }

        val supportedLocales = mutableSetOf<String>()
        var supportsSegmented = false

        if (onDeviceAvailable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            supportsSegmented = true
            val checkLocales = listOf("en-IN", "hi-IN")
            for (locale in checkLocales) {
                val supported = checkOnDeviceLocaleSupport(locale)
                if (supported) {
                    supportedLocales.add(locale)
                }
            }
        }

        val supportsEnIn = supportedLocales.any { it.equals("en-IN", ignoreCase = true) }
        val supportsHiIn = supportedLocales.any { it.equals("hi-IN", ignoreCase = true) }
        val supportsLangDetect = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        val summary = when {
            onDeviceAvailable && supportsEnIn && supportsHiIn ->
                "On-device offline recognition ready for English (India) & Hindi."
            onDeviceAvailable && supportsEnIn ->
                "On-device English (India) ready. Hindi offline pack may need download or System fallback."
            onDeviceAvailable ->
                "On-device recognition available, but en-IN/hi-IN offline packs were not confirmed."
            systemAvailable ->
                "On-device recognition unavailable. System recognizer (may use cloud) is available as explicit fallback."
            else ->
                "No Android speech recognition provider is available on this device."
        }

        return VoiceRecognitionCapabilities(
            isSystemRecognitionAvailable = systemAvailable,
            isOnDeviceRecognitionAvailable = onDeviceAvailable,
            onDeviceSupportedLanguages = supportedLocales,
            supportsEnglishIndiaOnDevice = supportsEnIn,
            supportsHindiIndiaOnDevice = supportsHiIn,
            supportsSegmentedSession = supportsSegmented,
            supportsLanguageDetection = supportsLangDetect,
            capabilitySummary = summary
        )
    }

    private suspend fun checkOnDeviceLocaleSupport(localeTag: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            mainHandler.post {
                var checker: SpeechRecognizer? = null
                try {
                    checker = SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
                    }
                    checker.checkRecognitionSupport(
                        intent,
                        appContext.mainExecutor,
                        object : RecognitionSupportCallback {
                            override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                                val installed = recognitionSupport.installedOnDeviceLanguages
                                val supported = recognitionSupport.supportedOnDeviceLanguages
                                val hasLocale = installed.any { it.equals(localeTag, ignoreCase = true) } ||
                                    supported.any { it.equals(localeTag, ignoreCase = true) }
                                checker?.destroy()
                                if (cont.isActive) cont.resume(hasLocale)
                            }

                            override fun onError(error: Int) {
                                checker?.destroy()
                                if (cont.isActive) cont.resume(false)
                            }
                        }
                    )
                } catch (t: Throwable) {
                    Log.w(TAG, "checkRecognitionSupport failed for $localeTag: ${t.message}")
                    checker?.destroy()
                    if (cont.isActive) cont.resume(false)
                }
            }
        }
    }

    override fun startListening(
        engine: VoiceRecognitionEngine,
        languageMode: VoiceLanguageMode,
        callbacks: VoiceRecognizerCallbacks
    ): Boolean {
        // Reuse the existing SpeechRecognizer IPC instance for the same engine to avoid
        // unnecessary destroy/recreate cycles on every restart.
        if (speechRecognizer != null && activeEngine != engine) {
            destroyInternal()
        }

        val recognizer = speechRecognizer ?: try {
            when (engine) {
                VoiceRecognitionEngine.ON_DEVICE -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
                    ) {
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                    } else {
                        return false
                    }
                }
                VoiceRecognitionEngine.SYSTEM -> {
                    if (SpeechRecognizer.isRecognitionAvailable(appContext)) {
                        SpeechRecognizer.createSpeechRecognizer(appContext)
                    } else {
                        return false
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to create SpeechRecognizer: ${t.message}", t)
            return false
        }.also {
            speechRecognizer = it
            activeEngine = engine
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = callbacks.onReadyForSpeech()
            override fun onBeginningOfSpeech() = callbacks.onBeginningOfSpeech()
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                val (fatal, msg) = mapError(error)
                callbacks.onError(error, fatal, msg)
            }

            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                callbacks.onFinalResult(text)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                callbacks.onPartialResult(text)
            }

            override fun onSegmentResults(segmentResults: Bundle) {
                val text = segmentResults
                    .getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                callbacks.onSegmentResult(text)
            }

            override fun onEndOfSegmentedSession() {
                callbacks.onEndOfSegmentedSession()
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = buildRecognizerIntent(engine, languageMode)
        return try {
            recognizer.startListening(intent)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "startListening failed: ${t.message}", t)
            destroyInternal()
            false
        }
    }

    private fun buildRecognizerIntent(
        engine: VoiceRecognitionEngine,
        languageMode: VoiceLanguageMode
    ): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)

            when (languageMode) {
                VoiceLanguageMode.AUTO -> {
                    // Prefer Indian English as primary anchor and enable API 34+ language detection where supported.
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES,
                            arrayListOf("en-IN", "hi-IN")
                        )
                    }
                }
                VoiceLanguageMode.ENGLISH -> {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
                }
                VoiceLanguageMode.HINDI -> {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                }
            }

            // Extend silence thresholds so natural breathing/thinking pauses do not end the
            // session and trigger provider restart beeps.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 10_000L)

            if (engine == VoiceRecognitionEngine.ON_DEVICE &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            ) {
                putExtra(
                    RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS
                )
            }
            // Note: Android's SpeechRecognizer API provides no documented extra to mute the
            // provider's own start/end earcon beeps; minimizing restarts is the only supported mitigation.
        }
    }

    override fun stopListening() {
        try {
            speechRecognizer?.stopListening()
        } catch (_: Throwable) {
        }
    }

    override fun resetRecognizer() {
        destroyInternal()
    }

    override fun destroy() {
        destroyInternal()
    }

    private fun destroyInternal() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Throwable) {
        } finally {
            speechRecognizer = null
            activeEngine = null
        }
    }

    private fun mapError(errorCode: Int): Pair<Boolean, String> {
        return when (errorCode) {
            SpeechRecognizer.ERROR_NO_MATCH -> false to "No speech matched."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> false to "Silence detected."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> false to "Speech recognizer is busy."
            SpeechRecognizer.ERROR_AUDIO -> false to "Microphone audio capture error."
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> false to "Network error from system recognition provider."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> true to "Microphone permission is required."
            SpeechRecognizer.ERROR_CLIENT -> true to "Speech recognizer client error."
            else -> false to "Speech recognition error (code $errorCode)."
        }
    }
}
