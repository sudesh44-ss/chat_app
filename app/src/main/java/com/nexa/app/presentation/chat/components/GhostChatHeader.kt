package com.nexa.app.presentation.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.theme.NexaGlassTokens
import com.nexa.app.presentation.common.glass.NexaGlassSurface

/**
 * Minimal Top Bar for Ghost Chat Mode.
 * Strictly enforces Chat-Only Mode:
 * - NO Voice Call button
 * - NO Video Call button
 * - Clean layout: Back Button | 👻 PeerName & Ephemeral Status | ⋮ Menu
 */
@Composable
fun GhostChatHeader(
    participantName: String,
    isPeerTyping: Boolean = false,
    onBack: () -> Unit,
    onOverflowClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = isSystemInDarkTheme()
    val surfaceColor = if (isDark) Color(0xDD121518) else Color(0xEEF8F9FA)
    val contentColor = if (isDark) Color.White else Color(0xFF111111)
    val subtitleColor = if (isDark) Color(0xFF9E9E9E) else Color(0xFF666666)

    NexaGlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = NexaGlassTokens.CardHorizontalPadding, vertical = 6.dp),
        shape = RoundedCornerShape(32.dp),
        surfaceColor = surfaceColor,
        elevation = 8.dp,
        borderColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f),
        borderWidth = 1.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Back Button (Interception triggers Leave Ghost Chat confirmation)
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Leave Ghost Chat",
                    tint = contentColor
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            // Ghost Icon Indicator
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(Color(0x2234D399), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_nexa_ghost),
                    contentDescription = null,
                    tint = Color(0xFF34D399),
                    modifier = Modifier.size(20.dp)
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            // Contact Info
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 2.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "👻 $participantName",
                        color = contentColor,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(if (isPeerTyping) MaterialTheme.colorScheme.primary else Color(0xFF34D399), CircleShape)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isPeerTyping) "Typing..." else "Ephemeral • Zero Storage",
                        color = if (isPeerTyping) MaterialTheme.colorScheme.primary else subtitleColor,
                        fontSize = 11.sp,
                        fontWeight = if (isPeerTyping) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Overflow Menu Button (Contains Ghost Info & Leave Ghost Chat only)
            IconButton(
                onClick = onOverflowClick,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_nexa_more_vert),
                    contentDescription = "Ghost Options",
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
