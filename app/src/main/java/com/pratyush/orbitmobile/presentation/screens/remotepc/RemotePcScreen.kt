package com.pratyush.orbitmobile.presentation.screens.remotepc

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.pratyush.orbitmobile.core.designsystem.theme.OrbitColors
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcModifier
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcMouseButton
import com.pratyush.orbitmobile.data.remote.remotepc.RemotePcVirtualKeys

private const val IME_SENTINEL = " "

@Composable
fun RemotePcScreen(
    viewModel: RemotePcViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val view = LocalView.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    var showHud by remember { mutableStateOf(true) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var imeFieldValue by remember { mutableStateOf(TextFieldValue(IME_SENTINEL, TextRange(1))) }

    BackHandler {
        if (uiState.showKeyboard) {
            viewModel.setKeyboardVisible(false)
            keyboardController?.hide()
        } else if (uiState.status != RemotePcConnectionStatus.DISCONNECTING) {
            viewModel.disconnectAndWait { onNavigateBack() }
        }
    }

    LaunchedEffect(uiState.showKeyboard) {
        if (uiState.showKeyboard) {
            runCatching {
                focusRequester.requestFocus()
                keyboardController?.show()
            }
        } else {
            keyboardController?.hide()
        }
    }

    // Lock to landscape & hide system bars while viewing Remote PC
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val previousOrientation = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val window = activity?.window
        val insetsController = window?.let { WindowCompat.getInsetsController(it, view) }
        insetsController?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController?.hide(WindowInsetsCompat.Type.systemBars())

        onDispose {
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
            if (previousOrientation != null) {
                activity.requestedOrientation = previousOrientation
            }
            if (activity?.isChangingConfigurations != true) {
                viewModel.disconnect()
            }
        }
    }

    val aspectRatio = remember(uiState.width, uiState.height) {
        if (uiState.width > 0 && uiState.height > 0) {
            uiState.width.toFloat() / uiState.height.toFloat()
        } else {
            16f / 9f
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it },
        contentAlignment = Alignment.Center
    ) {
        // Dedicated desktop viewport & gesture layer (sibling behind HUD, trackpad, and keyboard bar)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(uiState.width, uiState.height, containerSize) {
                    val controller = viewModel.touchController
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = true)
                        val firstNorm = RemotePcViewportMapper.mapTouchToNormalized(
                            touchX = firstDown.position.x,
                            touchY = firstDown.position.y,
                            containerWidth = containerSize.width.toFloat(),
                            containerHeight = containerSize.height.toFloat(),
                            videoWidth = uiState.width,
                            videoHeight = uiState.height
                        )
                        controller.onSinglePointerDown(firstDown.position.x, firstDown.position.y, firstNorm)
                        var wasTwoFinger = false

                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.any { it.isConsumed }) {
                                controller.onGestureCancelled()
                                break
                            }
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                val last = event.changes.lastOrNull()
                                if (!wasTwoFinger && last != null) {
                                    val upNorm = RemotePcViewportMapper.mapTouchToNormalized(
                                        touchX = last.position.x,
                                        touchY = last.position.y,
                                        containerWidth = containerSize.width.toFloat(),
                                        containerHeight = containerSize.height.toFloat(),
                                        videoWidth = uiState.width,
                                        videoHeight = uiState.height
                                    )
                                    controller.onSinglePointerUp(last.position.x, last.position.y, upNorm)
                                } else if (wasTwoFinger) {
                                    controller.onGestureCancelled()
                                }
                                break
                            }

                            if (pressed.size >= 2) {
                                val cx = (pressed[0].position.x + pressed[1].position.x) / 2f
                                val cy = (pressed[0].position.y + pressed[1].position.y) / 2f
                                if (!wasTwoFinger) {
                                    wasTwoFinger = true
                                    controller.onTwoFingerStart(cx, cy)
                                } else if (event.type == PointerEventType.Move) {
                                    controller.onTwoFingerMove(cx, cy)
                                }
                                event.changes.forEach { it.consume() }
                            } else if (!wasTwoFinger && event.type == PointerEventType.Move) {
                                val p = pressed[0]
                                val moveNorm = RemotePcViewportMapper.mapTouchToNormalized(
                                    touchX = p.position.x,
                                    touchY = p.position.y,
                                    containerWidth = containerSize.width.toFloat(),
                                    containerHeight = containerSize.height.toFloat(),
                                    videoWidth = uiState.width,
                                    videoHeight = uiState.height
                                )
                                controller.onSinglePointerMove(p.position.x, p.position.y, moveNorm)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            // Aspect-ratio preserved letterboxed SurfaceView
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                viewModel.onSurfaceAvailable(holder.surface)
                            }

                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                viewModel.onSurfaceAvailable(holder.surface)
                            }

                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                viewModel.onSurfaceDestroyed()
                            }
                        })
                    }
                },
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(aspectRatio, matchHeightConstraintsFirst = true)
            )
        }

        // Hidden IME capture field for native Android keyboard
        BasicTextField(
            value = imeFieldValue,
            onValueChange = { newValue ->
                val text = newValue.text
                if (text.isEmpty()) {
                    viewModel.sendSpecialKey(RemotePcVirtualKeys.VK_BACK, "Backspace")
                } else if (text.length > IME_SENTINEL.length) {
                    val delta = text.removePrefix(IME_SENTINEL)
                    if (delta.isNotEmpty()) {
                        viewModel.sendTypedText(delta)
                    }
                }
                imeFieldValue = TextFieldValue(IME_SENTINEL, TextRange(1))
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(
                onSend = { viewModel.sendSpecialKey(RemotePcVirtualKeys.VK_RETURN, "Enter") }
            ),
            modifier = Modifier
                .size(1.dp)
                .alpha(0f)
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type == KeyEventType.KeyDown) {
                        when (keyEvent.key) {
                            Key.Backspace -> {
                                viewModel.sendSpecialKey(RemotePcVirtualKeys.VK_BACK, "Backspace")
                                true
                            }
                            Key.Enter -> {
                                viewModel.sendSpecialKey(RemotePcVirtualKeys.VK_RETURN, "Enter")
                                true
                            }
                            else -> false
                        }
                    } else {
                        false
                    }
                }
        )

        // Loading / Connecting / Disconnecting overlay
        if (uiState.status == RemotePcConnectionStatus.CONNECTING ||
            uiState.status == RemotePcConnectionStatus.RECONNECTING ||
            uiState.status == RemotePcConnectionStatus.DISCONNECTING
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        color = OrbitColors.PurplePrimary,
                        modifier = Modifier.size(40.dp)
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = uiState.statusMessage,
                        color = OrbitColors.TextPrimary,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Error overlay
        if (uiState.status == RemotePcConnectionStatus.ERROR) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.82f)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp)
                ) {
                    Text(
                        text = "Remote PC Disconnected",
                        color = OrbitColors.TextPrimary,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = uiState.errorMessage ?: "Unable to connect to Windows stream.",
                        color = OrbitColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = { viewModel.reconnect() },
                            colors = ButtonDefaults.buttonColors(containerColor = OrbitColors.PurplePrimary)
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reconnect")
                        }
                        OutlinedButton(
                            onClick = {
                                viewModel.disconnectAndWait { onNavigateBack() }
                            }
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Disconnect", color = OrbitColors.TextPrimary)
                        }
                    }
                }
            }
        }

        // Floating HUD bar (top)
        AnimatedVisibility(
            visible = showHud || uiState.status != RemotePcConnectionStatus.STREAMING,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Status + Resolution/FPS + Input Status pill
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        val dotColor = when (uiState.status) {
                            RemotePcConnectionStatus.STREAMING -> OrbitColors.StatusOnline
                            RemotePcConnectionStatus.CONNECTING, RemotePcConnectionStatus.RECONNECTING -> OrbitColors.StatusConnecting
                            else -> OrbitColors.StatusOffline
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        val fpsToShow = if (uiState.measuredFps > 0) uiState.measuredFps else uiState.targetFps
                        Text(
                            text = "${uiState.width}×${uiState.height} • ${fpsToShow} FPS",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    if (uiState.inputReady) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color.Black.copy(alpha = 0.65f))
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.TouchApp,
                                contentDescription = null,
                                tint = OrbitColors.StatusOnline,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = uiState.feedbackLabel ?: "Touch Ready",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // Right controls: Trackpad toggle + Keyboard toggle + Disconnect
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                if (uiState.showFloatingTrackpad) OrbitColors.PurplePrimary
                                else Color.Black.copy(alpha = 0.65f)
                            )
                            .clickable { viewModel.toggleFloatingTrackpad() }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.TouchApp,
                            contentDescription = "Toggle Floating Trackpad",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                if (uiState.showKeyboard) OrbitColors.PurplePrimary
                                else Color.Black.copy(alpha = 0.65f)
                            )
                            .clickable { viewModel.toggleKeyboard() }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Keyboard,
                            contentDescription = "Toggle Keyboard",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(OrbitColors.StatusOffline.copy(alpha = 0.85f))
                            .clickable(enabled = uiState.status != RemotePcConnectionStatus.DISCONNECTING) {
                                viewModel.disconnectAndWait { onNavigateBack() }
                            }
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Disconnect",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Disconnect",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Floating Mini Trackpad overlay
        AnimatedVisibility(
            visible = uiState.showFloatingTrackpad && uiState.status == RemotePcConnectionStatus.STREAMING,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopStart)
        ) {
            RemotePcFloatingTrackpad(
                containerSize = containerSize,
                onRelativeMove = { dx, dy -> viewModel.sendRelativeMove(dx, dy) },
                onLeftClick = { viewModel.sendRelativeClick(RemotePcMouseButton.LEFT) },
                onRightClick = { viewModel.sendRelativeClick(RemotePcMouseButton.RIGHT) },
                onScroll = { dx, dy -> viewModel.sendTrackpadScroll(dx, dy) },
                onClose = { viewModel.setFloatingTrackpadVisible(false) }
            )
        }

        // Bottom Modifier & Shortcut Bar when keyboard is open
        AnimatedVisibility(
            visible = uiState.showKeyboard && uiState.status == RemotePcConnectionStatus.STREAMING,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .imePadding()
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .border(1.dp, OrbitColors.BorderSubtle.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ModifierChip("Ctrl", (uiState.activeModifiers and RemotePcModifier.CTRL) != 0) {
                    viewModel.toggleModifier(RemotePcModifier.CTRL)
                }
                ModifierChip("Alt", (uiState.activeModifiers and RemotePcModifier.ALT) != 0) {
                    viewModel.toggleModifier(RemotePcModifier.ALT)
                }
                ModifierChip("Shift", (uiState.activeModifiers and RemotePcModifier.SHIFT) != 0) {
                    viewModel.toggleModifier(RemotePcModifier.SHIFT)
                }
                ModifierChip("Win", (uiState.activeModifiers and RemotePcModifier.WIN) != 0) {
                    viewModel.toggleModifier(RemotePcModifier.WIN)
                }

                ShortcutChip("Ctrl+A") {
                    viewModel.sendShortcut(RemotePcVirtualKeys.VK_A, RemotePcModifier.CTRL, "Ctrl+A")
                }
                ShortcutChip("Ctrl+C") {
                    viewModel.sendShortcut(RemotePcVirtualKeys.VK_C, RemotePcModifier.CTRL, "Ctrl+C")
                }
                ShortcutChip("Ctrl+V") {
                    viewModel.sendShortcut(RemotePcVirtualKeys.VK_V, RemotePcModifier.CTRL, "Ctrl+V")
                }
                ShortcutChip("Alt+Tab") {
                    viewModel.sendShortcut(RemotePcVirtualKeys.VK_TAB, RemotePcModifier.ALT, "Alt+Tab")
                }
                ShortcutChip("Esc") {
                    viewModel.sendSpecialKey(RemotePcVirtualKeys.VK_ESCAPE, "Esc")
                }
                ShortcutChip("Tab") {
                    viewModel.sendSpecialKey(RemotePcVirtualKeys.VK_TAB, "Tab")
                }
                ShortcutChip("Del") {
                    viewModel.sendSpecialKey(RemotePcVirtualKeys.VK_DELETE, "Del")
                }
                ShortcutChip("Enter") {
                    viewModel.sendSpecialKey(RemotePcVirtualKeys.VK_RETURN, "Enter")
                }
            }
        }
    }
}

@Composable
private fun ModifierChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) OrbitColors.PurplePrimary else Color(0xFF1F2430))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ShortcutChip(
    label: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF282E3D))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = OrbitColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
