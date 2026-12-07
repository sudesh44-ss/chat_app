package com.nexa.app.presentation.common.avatar

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val NexaOnlineMintGreen = Color(0xFF10B981)

/**
 * Universal Avatar Bottom-Right Online Presence Indicator Badge (Green Dot 🟢).
 *
 * Rules:
 * - When [isGreenDotVisible] is false: Completely hidden (not rendered).
 * - When [isGreenDotVisible] is true and [isTyping] is false:
 *     Steady circular emerald-green dot (#10B981, 11dp) with 2dp matching surface cutout border.
 * - When [isGreenDotVisible] is true and [isTyping] is true:
 *     Smooth breathing/blinking pulse animation (alpha 0.35f ↔ 1.0f, scale 0.90f ↔ 1.15f over 650ms).
 */
@Composable
fun PresenceAvatarBadge(
    isGreenDotVisible: Boolean,
    isTyping: Boolean = false,
    modifier: Modifier = Modifier,
    size: Dp = 11.dp,
    cutoutBorderWidth: Dp = 2.dp,
    cutoutColor: Color = MaterialTheme.colorScheme.surface
) {
    if (!isGreenDotVisible) return

    if (isTyping) {
        val infiniteTransition = rememberInfiniteTransition(label = "PresenceGreenDotPulse")
        val alpha by infiniteTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 650, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "dotAlpha"
        )
        val scale by infiniteTransition.animateFloat(
            initialValue = 0.90f,
            targetValue = 1.15f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 650, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "dotScale"
        )

        Box(
            modifier = modifier
                .size(size)
                .scale(scale)
                .graphicsLayer { this.alpha = alpha }
                .clip(CircleShape)
                .background(cutoutColor)
                .padding(cutoutBorderWidth)
                .clip(CircleShape)
                .background(NexaOnlineMintGreen)
        )
    } else {
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(cutoutColor)
                .padding(cutoutBorderWidth)
                .clip(CircleShape)
                .background(NexaOnlineMintGreen)
        )
    }
}
