package com.pratyush.orbitmobile.presentation.screens.home.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pratyush.orbitmobile.core.designsystem.components.OrganicWaveBackground
import com.pratyush.orbitmobile.core.designsystem.theme.FeatureCardTokens
import com.pratyush.orbitmobile.core.designsystem.theme.OrbitColors

private val RemotePcCardTokens = FeatureCardTokens(
    cardSurface = Color(0xFF121A20),
    waveColor = Color(0xFF1F4E6E),
    iconContainer = Color(0xFF173D57),
    iconTint = Color(0xFF7DD3FC),
    arrowContainer = Color(0xFF1C4A69),
    arrowTint = Color.White
)

/**
 * Remote PC Feature Card: opens fullscreen landscape desktop video streaming.
 */
@Composable
fun RemotePcCard(
    onOpenRemotePc: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(175.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(RemotePcCardTokens.cardSurface)
            .border(1.dp, OrbitColors.BorderSubtle.copy(alpha = 0.4f), RoundedCornerShape(24.dp))
            .clickable { onOpenRemotePc() }
    ) {
        OrganicWaveBackground(
            waveColor = RemotePcCardTokens.waveColor.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxSize()
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(18.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(RemotePcCardTokens.iconContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DesktopWindows,
                        contentDescription = null,
                        tint = RemotePcCardTokens.iconTint,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(RemotePcCardTokens.arrowContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = "Open Remote PC",
                        tint = RemotePcCardTokens.arrowTint,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Column {
                Text(
                    text = "Remote PC",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = OrbitColors.TextPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Live desktop stream",
                    style = MaterialTheme.typography.bodySmall,
                    color = OrbitColors.TextSecondary
                )
            }
        }
    }
}
