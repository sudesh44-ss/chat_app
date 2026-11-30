package com.nexa.app.presentation.chat.components

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.presentation.common.glass.NexaGlassSurface
import java.time.LocalDate
import java.time.ZoneId

/**
 * Centered Liquid Glass date separator pill displayed between messages of different calendar days.
 * Dynamically resolves "TODAY", "YESTERDAY", or "EEEE, d MMMM yyyy".
 */
@Composable
fun ChatDateSeparator(
    timestamp: Long,
    modifier: Modifier = Modifier,
    currentDate: LocalDate? = null
) {
    val resolvedCurrentDate = currentDate ?: rememberCurrentLocalDateState().value
    val isDark = isSystemInDarkTheme()
    val zoneId = ZoneId.systemDefault()
    val formattedDate = remember(timestamp, resolvedCurrentDate, zoneId) {
        ChatDateSeparatorFormatter.formatSeparator(timestamp, resolvedCurrentDate, zoneId)
    }

    val surfaceColor = if (isDark) Color(0x33FFFFFF) else Color(0x18000000)
    val textColor = if (isDark) Color(0xDDFFFFFF) else Color(0xDD000000)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        NexaGlassSurface(
            shape = RoundedCornerShape(12.dp),
            surfaceColor = surfaceColor,
            elevation = 1.dp
        ) {
            Text(
                text = formattedDate,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = textColor,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
            )
        }
    }
}

/**
 * Backward-compatible delegating helper to format date separator labels.
 */
fun getDateSeparatorLabel(
    timestamp: Long,
    currentDate: LocalDate = LocalDate.now(ZoneId.systemDefault()),
    zoneId: ZoneId = ZoneId.systemDefault()
): String = ChatDateSeparatorFormatter.formatSeparator(timestamp, currentDate, zoneId)

/**
 * Backward-compatible delegating helper to check if two timestamps are on the same calendar day.
 */
fun isSameCalendarDay(timestamp1: Long, timestamp2: Long): Boolean =
    ChatDateSeparatorFormatter.isSameCalendarDay(timestamp1, timestamp2)

/**
 * Backward-compatible delegating Composable state for current local date.
 */
@Composable
fun rememberCurrentLocalDate(
    zoneId: ZoneId = ZoneId.systemDefault()
): State<LocalDate> = rememberCurrentLocalDateState(zoneId)
