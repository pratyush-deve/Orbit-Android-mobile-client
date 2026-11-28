package com.pratyush.orbitmobile.presentation.screens.remotepc

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.NearMe
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Compact, draggable floating mini-trackpad overlay for RemotePcScreen.
 * Uses relative cursor movement so movement never depends on card position.
 */
@Composable
fun RemotePcFloatingTrackpad(
    containerSize: IntSize,
    onRelativeMove: (dx: Int, dy: Int) -> Unit,
    onLeftClick: () -> Unit,
    onRightClick: () -> Unit,
    onScroll: (dx: Int, dy: Int) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    var initializedPosition by remember { mutableStateOf(false) }
    var offsetX by remember { mutableFloatStateOf(24f) }
    var offsetY by remember { mutableFloatStateOf(120f) }

    fun clampOffsets(x: Float, y: Float): Pair<Float, Float> {
        val marginPx = with(density) { 8.dp.toPx() }
        val maxX = (containerSize.width - cardSize.width - marginPx).coerceAtLeast(marginPx)
        val maxY = (containerSize.height - cardSize.height - marginPx).coerceAtLeast(marginPx)
        return x.coerceIn(marginPx, maxX) to y.coerceIn(marginPx, maxY)
    }

    LaunchedEffect(containerSize, cardSize) {
        if (containerSize.width > 0 && cardSize.width > 0) {
            if (!initializedPosition) {
                val marginPx = with(density) { 16.dp.toPx() }
                offsetX = (containerSize.width - cardSize.width - marginPx).coerceAtLeast(marginPx)
                offsetY = (containerSize.height - cardSize.height - marginPx).coerceAtLeast(marginPx)
                initializedPosition = true
            } else {
                val (cx, cy) = clampOffsets(offsetX, offsetY)
                offsetX = cx
                offsetY = cy
            }
        }
    }

    Column(
        modifier = modifier
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
            .width(248.dp)
            .onSizeChanged { cardSize = it }
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xE8242428))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!down.isConsumed) down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { if (!it.isConsumed) it.consume() }
                        if (event.changes.none { it.pressed }) break
                    }
                }
            }
            .padding(12.dp)
    ) {
        // Header with Trackpad title, Drag Handle, and Close (X)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(containerSize, cardSize) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.isConsumed) return@awaitEachGesture
                        down.consume()
                        val grabOffsetX = down.position.x
                        val grabOffsetY = down.position.y
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            if (event.type == PointerEventType.Move) {
                                val dx = change.position.x - grabOffsetX
                                val dy = change.position.y - grabOffsetY
                                change.consume()
                                val (nx, ny) = clampOffsets(offsetX + dx, offsetY + dy)
                                offsetX = nx
                                offsetY = ny
                            }
                        }
                    }
                }
                .padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Trackpad",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )

            Icon(
                imageVector = Icons.Outlined.DragIndicator,
                contentDescription = "Drag Trackpad",
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.size(18.dp)
            )

            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onClose() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Close Trackpad",
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Relative touch-sensitive trackpad surface
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF161619))
                .pointerInput(Unit) {
                    val sensitivity = 1.45f
                    val tapSlopPx = 14f
                    val tapMaxMs = 260L

                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        firstDown.consume()
                        val downTime = System.currentTimeMillis()
                        val startX = firstDown.position.x
                        val startY = firstDown.position.y
                        var prevX = startX
                        var prevY = startY
                        var accumX = 0f
                        var accumY = 0f
                        var moved = false
                        var wasTwoFinger = false
                        var prevScrollX = 0f
                        var prevScrollY = 0f
                        var scrollAccumX = 0f
                        var scrollAccumY = 0f

                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                            val pressed = event.changes.filter { it.pressed }

                            if (pressed.isEmpty()) {
                                val elapsed = System.currentTimeMillis() - downTime
                                if (!wasTwoFinger && !moved && elapsed <= tapMaxMs) {
                                    onLeftClick()
                                }
                                break
                            }

                            if (pressed.size >= 2) {
                                val cx = (pressed[0].position.x + pressed[1].position.x) / 2f
                                val cy = (pressed[0].position.y + pressed[1].position.y) / 2f
                                if (!wasTwoFinger) {
                                    wasTwoFinger = true
                                    moved = true
                                    prevScrollX = cx
                                    prevScrollY = cy
                                } else if (event.type == PointerEventType.Move) {
                                    scrollAccumX += (cx - prevScrollX) * 2.2f
                                    scrollAccumY += (cy - prevScrollY) * 2.2f
                                    prevScrollX = cx
                                    prevScrollY = cy
                                    val sx = scrollAccumX.toInt()
                                    val sy = scrollAccumY.toInt()
                                    if (sx != 0 || sy != 0) {
                                        scrollAccumX -= sx
                                        scrollAccumY -= sy
                                        onScroll(sx, sy)
                                    }
                                }
                            } else if (!wasTwoFinger && event.type == PointerEventType.Move) {
                                val p = pressed[0]
                                val dx = p.position.x - prevX
                                val dy = p.position.y - prevY
                                prevX = p.position.x
                                prevY = p.position.y

                                if (!moved && hypot((p.position.x - startX).toDouble(), (p.position.y - startY).toDouble()) >= tapSlopPx) {
                                    moved = true
                                }

                                accumX += dx * sensitivity
                                accumY += dy * sensitivity
                                val emitX = accumX.toInt()
                                val emitY = accumY.toInt()
                                if (emitX != 0 || emitY != 0) {
                                    accumX -= emitX
                                    accumY -= emitY
                                    onRelativeMove(emitX, emitY)
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Outlined.NearMe,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Move your finger here",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Left & Right Click buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TrackpadActionButton(
                label = "Left click",
                onClick = onLeftClick,
                modifier = Modifier.weight(1f)
            )
            TrackpadActionButton(
                label = "Right click",
                onClick = onRightClick,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun TrackpadActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF2D2D33))
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.92f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
