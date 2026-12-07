package com.nexa.app.presentation.chat.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexa.app.R
import com.nexa.app.core.theme.NexaBadgeMonospace
import com.nexa.app.core.theme.NexaWarningOrange
import com.nexa.app.data.local.preferences.TransportRouteMode
import com.nexa.app.domain.model.TransportType
import com.nexa.app.presentation.common.glass.NexaGlassSurface

typealias ChatTransportMode = TransportRouteMode

enum class NexaTransportOption {
    INTERNET,
    SMS,
    MESH_BLUETOOTH,
    AUTO
}

/**
 * Compact, floating top-right DropdownMenu for Transport Routing Mode.
 * Anchored directly beneath the `ic_route` icon in NexaChatHeader.
 *
 * Matching Three-Dots menu style:
 * - Corner radius: 16.dp
 * - Surface color: #1A1D21 (dark-slate)
 * - Border: 1.dp #2E333D
 * - Width: widthIn(min = 190.dp, max = 225.dp)
 * - Single-line items:
 *   - Left: 20.dp monochrome stroke icon
 *   - Center: Clean single-line label (Auto, Internet, Mesh, SMS)
 *   - Right: Subtle mint checkmark (✓, #34D399) on active mode
 *   - SMS: Muted (alpha = 0.45f) with inline "(Not shared)" tag and a privacy toast if tapped when
 *     the peer has not shared a phone number and it is not saved in the local address book.
 */
@Composable
fun TransportModeDropdownMenu(
    expanded: Boolean,
    currentMode: TransportRouteMode,
    isPeerPhoneAvailable: Boolean,
    onModeSelected: (TransportRouteMode) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(
            surface = Color(0xFF1A1D21)
        )
    ) {
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            shape = RoundedCornerShape(16.dp),
            modifier = modifier
                .widthIn(min = 190.dp, max = 225.dp)
                .background(Color(0xFF1A1D21), RoundedCornerShape(16.dp))
                .border(
                    BorderStroke(1.dp, Color(0xFF2E333D)),
                    RoundedCornerShape(16.dp)
                )
        ) {
            // 1. Auto
            TransportModeDropdownItem(
                label = "Auto",
                iconRes = R.drawable.ic_transport_auto,
                isSelected = currentMode == TransportRouteMode.AUTO,
                isEnabled = true,
                onClick = {
                    onModeSelected(TransportRouteMode.AUTO)
                    onDismiss()
                }
            )

            // 2. Internet
            TransportModeDropdownItem(
                label = "Internet",
                iconRes = R.drawable.ic_transport_internet,
                isSelected = currentMode == TransportRouteMode.INTERNET,
                isEnabled = true,
                onClick = {
                    onModeSelected(TransportRouteMode.INTERNET)
                    onDismiss()
                }
            )

            // 3. Mesh
            TransportModeDropdownItem(
                label = "Mesh",
                iconRes = R.drawable.ic_transport_mesh,
                isSelected = currentMode == TransportRouteMode.MESH,
                isEnabled = true,
                onClick = {
                    onModeSelected(TransportRouteMode.MESH)
                    onDismiss()
                }
            )

            // 4. SMS
            TransportModeDropdownItem(
                label = "SMS",
                iconRes = R.drawable.ic_transport_sms,
                isSelected = isPeerPhoneAvailable && currentMode == TransportRouteMode.SMS,
                isEnabled = isPeerPhoneAvailable,
                unavailableTag = if (!isPeerPhoneAvailable) "(Not shared)" else null,
                onClick = {
                    if (isPeerPhoneAvailable) {
                        onModeSelected(TransportRouteMode.SMS)
                        onDismiss()
                    } else {
                        Toast.makeText(
                            context,
                            com.nexa.app.core.sms.SmsPhonePrivacyGuard.PHONE_NOT_SHARED_MESSAGE,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            )
        }
    }
}

@Composable
private fun TransportModeDropdownItem(
    label: String,
    iconRes: Int,
    isSelected: Boolean,
    isEnabled: Boolean,
    unavailableTag: String? = null,
    onClick: () -> Unit
) {
    val rowModifier = Modifier
        .fillMaxWidth()
        .clickable(onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 12.dp)
        .let { if (!isEnabled) it.alpha(0.45f) else it }

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = label,
            tint = if (isSelected) Color(0xFF34D399) else Color.White,
            modifier = Modifier.size(20.dp)
        )

        Spacer(modifier = Modifier.width(12.dp))

        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 14.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                color = Color.White
            )
            if (unavailableTag != null) {
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = unavailableTag,
                    fontSize = 11.sp,
                    color = Color(0xFF94A3B8)
                )
            }
        }

        if (isSelected) {
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                painter = painterResource(id = R.drawable.ic_nexa_check),
                contentDescription = "Active Mode",
                tint = Color(0xFF34D399),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/**
 * Legacy modal bottom sheet kept for backwards compatibility.
 */
@Composable
fun TransportModeSelectorSheet(
    currentMode: TransportRouteMode,
    isPeerPhoneAvailable: Boolean,
    onModeSelected: (TransportRouteMode) -> Unit,
    modifier: Modifier = Modifier
) {
    TransportModeDropdownMenu(
        expanded = true,
        currentMode = currentMode,
        isPeerPhoneAvailable = isPeerPhoneAvailable,
        onModeSelected = onModeSelected,
        onDismiss = {}
    )
}

/**
 * Legacy Message Transport Selector supporting NexaTransportOption.
 */
@Composable
fun NexaTransportSelector(
    currentOption: NexaTransportOption,
    onOptionSelected: (NexaTransportOption) -> Unit,
    modifier: Modifier = Modifier,
    isSmsSupported: Boolean = false
) {
    val mode = when (currentOption) {
        NexaTransportOption.AUTO -> TransportRouteMode.AUTO
        NexaTransportOption.INTERNET -> TransportRouteMode.INTERNET
        NexaTransportOption.MESH_BLUETOOTH -> TransportRouteMode.MESH
        NexaTransportOption.SMS -> TransportRouteMode.SMS
    }
    TransportModeDropdownMenu(
        expanded = true,
        currentMode = mode,
        isPeerPhoneAvailable = isSmsSupported,
        onModeSelected = { selected ->
            onOptionSelected(
                when (selected) {
                    TransportRouteMode.AUTO -> NexaTransportOption.AUTO
                    TransportRouteMode.INTERNET -> NexaTransportOption.INTERNET
                    TransportRouteMode.MESH -> NexaTransportOption.MESH_BLUETOOTH
                    TransportRouteMode.SMS -> NexaTransportOption.SMS
                }
            )
        },
        onDismiss = {}
    )
}
