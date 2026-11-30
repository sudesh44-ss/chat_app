package com.nexa.app.presentation.chat.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

/**
 * Pure timestamp-based dynamic date separator formatter and midnight rollover coordinator.
 *
 * Enforces Zero Hardcoded Strings in persistence:
 * 1. Every message / media item stores its immutable epoch millis timestamp in SQLite/Room.
 * 2. Labels are resolved dynamically against the user's current device timezone (ZoneId.systemDefault()).
 * 3. Contemporaneous items on the same LocalDate share a single date separator pill.
 * 4. At 00:00 midnight local time, all visible date separators recompose live (TODAY -> YESTERDAY,
 *    YESTERDAY -> EEEE, d MMMM yyyy) without reloading the chat.
 */
object ChatDateSeparatorFormatter {

    /**
     * Converts UTC epoch milliseconds to LocalDate in the specified (or default) timezone.
     */
    fun toLocalDate(
        timestamp: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): LocalDate {
        return Instant.ofEpochMilli(timestamp).atZone(zoneId).toLocalDate()
    }

    /**
     * Formats an epoch millisecond timestamp into a dynamic date separator label:
     * - "TODAY" (if messageDate == currentDate)
     * - "YESTERDAY" (if messageDate == currentDate.minusDays(1))
     * - "EEEE, d MMMM yyyy" (e.g. "Thursday, 10 September 2026")
     */
    fun formatSeparator(
        timestamp: Long,
        currentDate: LocalDate = LocalDate.now(ZoneId.systemDefault()),
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val messageDate = toLocalDate(timestamp, zoneId)
        val today = currentDate
        val yesterday = today.minusDays(1)

        return when (messageDate) {
            today -> "TODAY"
            yesterday -> "YESTERDAY"
            else -> {
                val formatter = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", locale)
                messageDate.format(formatter)
            }
        }
    }

    /**
     * Returns true if two UTC epoch millisecond timestamps fall on the same calendar day in the given timezone.
     */
    fun isSameCalendarDay(
        timestamp1: Long,
        timestamp2: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        val date1 = toLocalDate(timestamp1, zoneId)
        val date2 = toLocalDate(timestamp2, zoneId)
        return date1 == date2
    }

    /**
     * Calculates the exact number of milliseconds remaining until next 00:00 midnight in the specified timezone.
     */
    fun millisUntilNextLocalMidnight(
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMillis: Long = System.currentTimeMillis()
    ): Long {
        val now = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(zoneId)
        return max(1L, nextMidnight.toInstant().toEpochMilli() - nowMillis)
    }

    /**
     * Groups chronological items by calendar day so that contiguous items sharing the same
     * LocalDate appear under a single date separator.
     */
    fun <T> groupContiguousByDate(
        items: List<T>,
        timestampSelector: (T) -> Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<List<T>> {
        if (items.isEmpty()) return emptyList()
        val groups = mutableListOf<MutableList<T>>()
        var currentGroup = mutableListOf<T>()
        var lastDate: LocalDate? = null

        for (item in items) {
            val itemDate = toLocalDate(timestampSelector(item), zoneId)
            if (lastDate == null || itemDate == lastDate) {
                currentGroup.add(item)
            } else {
                groups.add(currentGroup)
                currentGroup = mutableListOf(item)
            }
            lastDate = itemDate
        }
        if (currentGroup.isNotEmpty()) {
            groups.add(currentGroup)
        }
        return groups
    }
}

/**
 * Reactive Compose state providing current local date that updates dynamically at midnight
 * (delaying millisUntilNextLocalMidnight + 50ms) and listens for system ACTION_DATE_CHANGED
 * and ACTION_TIMEZONE_CHANGED broadcasts.
 */
@Composable
fun rememberCurrentLocalDateState(
    zoneId: ZoneId = ZoneId.systemDefault()
): State<LocalDate> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentDateState = remember { mutableStateOf(LocalDate.now(zoneId)) }

    // 1. Listen for system date, timezone, and time change broadcast intents
    DisposableEffect(context, zoneId) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                currentDateState.value = LocalDate.now(ZoneId.systemDefault())
            }
        }
        context.registerReceiver(receiver, filter)
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
        }
    }

    // 2. Lifecycle observer to re-synchronize when user returns to chat
    DisposableEffect(lifecycleOwner, zoneId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME || event == Lifecycle.Event.ON_START) {
                currentDateState.value = LocalDate.now(ZoneId.systemDefault())
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // 3. Live midnight tick: sleep until exact local 00:00 midnight + 50ms buffer
    LaunchedEffect(lifecycleOwner, zoneId) {
        while (isActive) {
            val currentZone = ZoneId.systemDefault()
            val waitMillis = ChatDateSeparatorFormatter.millisUntilNextLocalMidnight(currentZone) + 50L
            delay(waitMillis)
            currentDateState.value = LocalDate.now(ZoneId.systemDefault())
        }
    }

    return currentDateState
}
