package com.pratyush.orbitmobile.presentation.screens.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LaptopWindows
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pratyush.orbitmobile.core.designsystem.theme.OrbitColors
import com.pratyush.orbitmobile.domain.model.VoiceAiResponseState
import com.pratyush.orbitmobile.domain.model.VoiceAiStatus
import com.pratyush.orbitmobile.domain.model.VoiceLanguageMode
import com.pratyush.orbitmobile.domain.model.VoiceRecognitionEngine
import com.pratyush.orbitmobile.domain.model.VoiceSessionState
import com.pratyush.orbitmobile.domain.model.VoiceTranscriptSegment
import com.pratyush.orbitmobile.domain.model.VoiceTransportState
import com.pratyush.orbitmobile.services.VoiceSessionService

private val OrbitStatusIdle = Color(0xFFA855F7)
private val OrbitStatusListening = Color(0xFFC084FC)
private val OrbitStatusCompleted = Color(0xFF10B981)
private val OrbitStatusError = Color(0xFFEF4444)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceCommandScreen(
    viewModel: VoiceSessionViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.onPermissionGrantedAndStart {
                VoiceSessionService.start(context)
            }
        } else {
            viewModel.onPermissionDenied()
        }
    }

    val handleMicTap = {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        viewModel.onToggleMicrophone(
            hasAudioPermission = hasPerm,
            onRequestPermission = { audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            onStartService = { VoiceSessionService.start(context) },
            onStopService = { VoiceSessionService.stop(context) }
        )
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
        containerColor = OrbitColors.PitchBlack,
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "Voice Command PC",
                        style = MaterialTheme.typography.titleMedium,
                        color = OrbitColors.TextPrimary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = OrbitColors.TextPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = OrbitColors.PitchBlack
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Top Section — Windows PC LAN Connection Status
            PcConnectionStatusBanner(
                status = uiState.pcConnectionStatus,
                deviceName = uiState.pcDeviceName,
                explanation = uiState.connectionExplanation
            )

            // 2. Centre Section — Interactive Microphone, Language Mode & Status
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                LanguageModeSelector(
                    selectedMode = uiState.session.settings.languageMode,
                    enabled = !uiState.session.state.isActive,
                    onSelectMode = viewModel::onSelectLanguageMode
                )

                Spacer(modifier = Modifier.height(20.dp))

                CentralMicrophoneControl(
                    sessionState = uiState.session.state,
                    enabled = uiState.canActivateMicrophone || uiState.session.state.isActive,
                    onClick = handleMicTap
                )

                Spacer(modifier = Modifier.height(16.dp))

                SessionStateCaption(
                    state = uiState.session.state,
                    statusMessage = uiState.session.statusMessage,
                    errorMessage = uiState.session.errorMessage,
                    activeEngine = uiState.session.activeEngine,
                    canActivate = uiState.canActivateMicrophone
                )

                // Explicit System Recognizer fallback card when on-device is unavailable
                if (!uiState.session.capabilities.isOnDeviceRecognitionAvailable &&
                    uiState.session.capabilities.isSystemRecognitionAvailable &&
                    !uiState.session.state.isActive
                ) {
                    Spacer(modifier = Modifier.height(12.dp))
                    SystemFallbackCard(
                        isFallbackEnabled = uiState.session.settings.allowSystemFallback,
                        onToggleFallback = viewModel::onToggleSystemFallback
                    )
                }

                // Contextual OPPO ColorOS battery guidance only if interrupted
                if (uiState.session.showOppoBatteryTip) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OppoBatteryTipBanner()
                }
            }

            // 3. Bottom Section — AI Response (when active/completed) + Live Transcription Panel
            if (uiState.aiResponse.status != VoiceAiStatus.IDLE) {
                AiResponseCard(
                    aiResponse = uiState.aiResponse,
                    onCancel = viewModel::onCancelAiRequest,
                    onDismiss = viewModel::onDismissAiResponse
                )
            }

            LiveTranscriptPanel(
                segments = uiState.session.committedSegments,
                partialText = uiState.session.partialText,
                isListening = uiState.session.state.isActive,
                canSend = uiState.canActivateMicrophone &&
                    uiState.session.committedSegments.isNotEmpty() &&
                    uiState.aiResponse.status != VoiceAiStatus.SENDING &&
                    uiState.aiResponse.status != VoiceAiStatus.WAITING_FOR_WINDOWS,
                onSend = viewModel::onSubmitUtterance,
                onClear = viewModel::onClearTranscript,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (uiState.aiResponse.status != VoiceAiStatus.IDLE) 180.dp else 240.dp)
                    .padding(bottom = 12.dp)
            )
        }
    }
}

@Composable
private fun PcConnectionStatusBanner(
    status: VoicePcConnectionStatus,
    deviceName: String?,
    explanation: String
) {
    val (statusLabel, accentColor, icon) = when (status) {
        VoicePcConnectionStatus.CONNECTED_LAN -> Triple(
            "Connected to PC",
            OrbitStatusCompleted,
            Icons.Rounded.LaptopWindows
        )
        VoicePcConnectionStatus.CONNECTING -> Triple(
            "Connecting",
            OrbitStatusListening,
            Icons.Rounded.LaptopWindows
        )
        VoicePcConnectionStatus.LAN_UNAVAILABLE -> Triple(
            "LAN unavailable",
            OrbitStatusError,
            Icons.Rounded.WifiOff
        )
        VoicePcConnectionStatus.DISCONNECTED -> Triple(
            "Disconnected",
            OrbitStatusError,
            Icons.Rounded.WifiOff
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = OrbitColors.SurfaceCard,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(accentColor.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = statusLabel,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(accentColor, CircleShape)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (!deviceName.isNullOrBlank()) "$statusLabel • $deviceName" else statusLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = OrbitColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = explanation,
                    style = MaterialTheme.typography.bodySmall,
                    color = OrbitColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun LanguageModeSelector(
    selectedMode: VoiceLanguageMode,
    enabled: Boolean,
    onSelectMode: (VoiceLanguageMode) -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        VoiceLanguageMode.entries.forEach { mode ->
            val selected = mode == selectedMode
            FilterChip(
                selected = selected,
                enabled = enabled,
                onClick = { onSelectMode(mode) },
                label = {
                    Text(
                        text = mode.displayName,
                        style = MaterialTheme.typography.labelMedium
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = OrbitStatusIdle.copy(alpha = 0.22f),
                    selectedLabelColor = OrbitColors.TextPrimary,
                    containerColor = OrbitColors.SurfaceCard,
                    labelColor = OrbitColors.TextSecondary
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = enabled,
                    selected = selected,
                    selectedBorderColor = OrbitStatusIdle,
                    borderColor = OrbitColors.BorderSubtle
                )
            )
        }
    }
}

@Composable
private fun CentralMicrophoneControl(
    sessionState: VoiceSessionState,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val isListening = sessionState == VoiceSessionState.LISTENING
    val isBusy = sessionState == VoiceSessionState.CONNECTING ||
        sessionState == VoiceSessionState.STARTING ||
        sessionState == VoiceSessionState.RECOGNIZER_RESTARTING ||
        sessionState == VoiceSessionState.STOPPING

    val infiniteTransition = rememberInfiniteTransition(label = "micPulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.28f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "micPulseScale"
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "micPulseAlpha"
    )

    val containerColor by animateColorAsState(
        targetValue = when {
            !enabled -> OrbitColors.SurfaceCardElevated
            sessionState == VoiceSessionState.ERROR -> OrbitStatusError
            sessionState.isActive -> OrbitStatusListening
            else -> OrbitStatusIdle
        },
        label = "micContainerColor"
    )

    val buttonScale by animateFloatAsState(
        targetValue = if (isListening) 1.04f else 1f,
        label = "micButtonScale"
    )

    val actionDescription = if (sessionState.isActive) {
        "Stop listening"
    } else {
        "Start voice command listening"
    }

    Box(
        modifier = Modifier.size(180.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isListening) {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .scale(pulseScale)
                    .alpha(pulseAlpha)
                    .background(OrbitStatusListening, CircleShape)
            )
            Box(
                modifier = Modifier
                    .size(148.dp)
                    .background(OrbitStatusListening.copy(alpha = 0.14f), CircleShape)
            )
        }

        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = CircleShape,
            color = containerColor,
            shadowElevation = if (enabled) 10.dp else 0.dp,
            modifier = Modifier
                .size(124.dp)
                .scale(buttonScale)
                .semantics { contentDescription = actionDescription }
        ) {
            Box(contentAlignment = Alignment.Center) {
                AnimatedContent(
                    targetState = sessionState,
                    label = "micIconTransition"
                ) { state ->
                    when {
                        isBusy -> {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 3.5.dp,
                                strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                        state == VoiceSessionState.LISTENING -> {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = "Stop Listening",
                                    tint = Color.Black,
                                    modifier = Modifier.size(40.dp)
                                )
                                Text(
                                    text = "STOP",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = Color.Black
                                )
                            }
                        }
                        state == VoiceSessionState.INTERRUPTED -> {
                            Icon(
                                imageVector = Icons.Rounded.PauseCircleOutline,
                                contentDescription = "Interrupted — Tap to Stop",
                                tint = Color.Black,
                                modifier = Modifier.size(44.dp)
                            )
                        }
                        state == VoiceSessionState.ERROR -> {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = "Retry Voice Command",
                                tint = Color.White,
                                modifier = Modifier.size(44.dp)
                            )
                        }
                        else -> {
                            Icon(
                                imageVector = Icons.Rounded.Mic,
                                contentDescription = "Start Voice Command",
                                tint = if (enabled) Color.White else OrbitColors.TextTertiary,
                                modifier = Modifier.size(46.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionStateCaption(
    state: VoiceSessionState,
    statusMessage: String?,
    errorMessage: String?,
    activeEngine: VoiceRecognitionEngine,
    canActivate: Boolean
) {
    val headline = when (state) {
        VoiceSessionState.IDLE -> if (canActivate) "Tap microphone to start" else "LAN connection required"
        VoiceSessionState.CONNECTING -> "Connecting voice service..."
        VoiceSessionState.STARTING -> "Preparing speech recognizer..."
        VoiceSessionState.LISTENING -> "Listening..."
        VoiceSessionState.RECOGNIZER_RESTARTING -> "Refreshing continuous listener..."
        VoiceSessionState.INTERRUPTED -> "Session paused"
        VoiceSessionState.STOPPING -> "Stopping..."
        VoiceSessionState.ERROR -> "Voice session error"
    }

    val subline = when {
        state == VoiceSessionState.ERROR && !errorMessage.isNullOrBlank() -> errorMessage
        !statusMessage.isNullOrBlank() -> statusMessage
        state.isActive -> "Engine: ${activeEngine.displayName} • Tap again to stop"
        else -> "Engine: ${activeEngine.displayName}"
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(horizontal = 16.dp)
    ) {
        Text(
            text = headline,
            style = MaterialTheme.typography.titleMedium,
            color = if (state == VoiceSessionState.ERROR) OrbitStatusError else OrbitColors.TextPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = subline,
            style = MaterialTheme.typography.bodySmall,
            color = OrbitColors.TextSecondary,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SystemFallbackCard(
    isFallbackEnabled: Boolean,
    onToggleFallback: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = OrbitColors.SurfaceCard,
        border = BorderStroke(1.dp, OrbitColors.BorderSubtle)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "System Recognizer Fallback",
                    style = MaterialTheme.typography.labelLarge,
                    color = OrbitColors.TextPrimary
                )
                Text(
                    text = "On-device model unavailable. System recognition may send audio to Google servers.",
                    style = MaterialTheme.typography.bodySmall,
                    color = OrbitColors.TextSecondary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Switch(
                checked = isFallbackEnabled,
                onCheckedChange = onToggleFallback
            )
        }
    }
}

@Composable
private fun OppoBatteryTipBanner() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = OrbitColors.SurfaceCardElevated,
        border = BorderStroke(1.dp, OrbitStatusIdle.copy(alpha = 0.4f))
    ) {
        Text(
            text = "Tip for OPPO/ColorOS: For long screen-off sessions, allow background activity and set Battery usage to \"Don't optimize\" for OrbitMobile.",
            style = MaterialTheme.typography.bodySmall,
            color = OrbitColors.TextSecondary,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun AiResponseCard(
    aiResponse: VoiceAiResponseState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val accentColor = when (aiResponse.status) {
        VoiceAiStatus.SENDING, VoiceAiStatus.WAITING_FOR_WINDOWS -> OrbitStatusListening
        VoiceAiStatus.COMPLETED -> OrbitStatusCompleted
        VoiceAiStatus.ERROR, VoiceAiStatus.CANCELLED -> OrbitStatusError
        VoiceAiStatus.IDLE -> OrbitStatusIdle
    }
    val title = when (aiResponse.status) {
        VoiceAiStatus.SENDING -> "Sending to Windows..."
        VoiceAiStatus.WAITING_FOR_WINDOWS -> "Waiting for Antigravity..."
        VoiceAiStatus.COMPLETED -> "Antigravity Response"
        VoiceAiStatus.ERROR -> "AI Error"
        VoiceAiStatus.CANCELLED -> "Cancelled"
        VoiceAiStatus.IDLE -> ""
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = OrbitColors.SurfaceCardElevated,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        color = accentColor
                    )
                }

                if (aiResponse.status == VoiceAiStatus.SENDING || aiResponse.status == VoiceAiStatus.WAITING_FOR_WINDOWS) {
                    TextButton(
                        onClick = onCancel,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("Cancel", color = OrbitStatusError)
                    }
                } else {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss response",
                            tint = OrbitColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (aiResponse.status == VoiceAiStatus.SENDING || aiResponse.status == VoiceAiStatus.WAITING_FOR_WINDOWS) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = accentColor,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = aiResponse.submittedUtterance ?: "Processing...",
                        style = MaterialTheme.typography.bodySmall,
                        color = OrbitColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else if (!aiResponse.responseText.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = aiResponse.responseText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = OrbitColors.TextPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(84.dp)
                        .verticalScroll(rememberScrollState())
                )
            } else if (!aiResponse.errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = aiResponse.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = OrbitStatusError
                )
            }
        }
    }
}

@Composable
private fun LiveTranscriptPanel(
    segments: List<VoiceTranscriptSegment>,
    partialText: String,
    isListening: Boolean,
    canSend: Boolean,
    onSend: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    LaunchedEffect(segments.size, partialText) {
        val totalItems = segments.size + if (partialText.isNotBlank()) 1 else 0
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = OrbitColors.SurfaceCard,
        border = BorderStroke(1.dp, OrbitColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = if (isListening) OrbitStatusListening else OrbitColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Live transcription",
                        style = MaterialTheme.typography.titleSmall,
                        color = OrbitColors.TextPrimary
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (canSend) {
                        TextButton(
                            onClick = onSend,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send to Antigravity",
                                tint = OrbitStatusCompleted,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Send", color = OrbitStatusCompleted)
                        }
                    }

                    if (!isListening && (segments.isNotEmpty() || partialText.isNotBlank())) {
                        TextButton(
                            onClick = onClear,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Clear transcript",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Clear")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (segments.isEmpty() && partialText.isBlank()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isListening) {
                            "Speak naturally in English or Hindi..."
                        } else {
                            "Tap the microphone above to start live transcription."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = OrbitColors.TextTertiary,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(
                        items = segments,
                        key = { it.id }
                    ) { segment ->
                        Text(
                            text = segment.text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = OrbitColors.TextPrimary
                        )
                    }
                    if (partialText.isNotBlank()) {
                        item(key = "partial_live_item") {
                            Text(
                                text = "$partialText...",
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontStyle = FontStyle.Italic
                                ),
                                color = OrbitStatusListening
                            )
                        }
                    }
                }
            }
        }
    }
}
