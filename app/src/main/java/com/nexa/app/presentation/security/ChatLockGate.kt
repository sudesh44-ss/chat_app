package com.nexa.app.presentation.security

import android.app.Activity
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.nexa.app.R
import com.nexa.app.presentation.common.glass.NexaGlassSurface

/**
 * Wraps a locked chat with a biometric gate. The unlock state lives only for this composition,
 * so leaving the chat re-locks it.
 */
@Composable
fun ChatLockGate(
    chatTitle: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit
) {
    var unlocked by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    if (unlocked) {
        content()
        return
    }

    val context = LocalContext.current
    val activity = context as? Activity
    val isDark = isSystemInDarkTheme()
    val background = if (isDark) Color(0xFF0B0F14) else Color(0xFFF8FAFC)
    val textColor = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val subTextColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)

    fun tryBiometric() {
        val act = activity ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            error = "Biometric unlock needs Android 9 or newer"
            return
        }
        if (act.isFinishing || act.isDestroyed) return
        val executor = ContextCompat.getMainExecutor(context)
        val prompt = BiometricPrompt.Builder(act)
            .setTitle("Unlock $chatTitle")
            .setSubtitle("Confirm your identity to open this locked chat")
            .setNegativeButton("Cancel", executor) { _, _ -> }
            .build()
        prompt.authenticate(
            CancellationSignal(),
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    error = null
                    unlocked = true
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED &&
                        errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                    ) {
                        error = errString?.toString() ?: "Biometric unlock unavailable"
                    }
                }
            }
        )
    }

    LaunchedEffect(Unit) { tryBiometric() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(background)
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            NexaGlassSurface(
                modifier = Modifier.size(74.dp),
                shape = CircleShape,
                surfaceColor = Color(0xFF34D399).copy(alpha = 0.14f),
                borderColor = Color(0xFF34D399).copy(alpha = 0.35f),
                elevation = 0.dp
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(R.drawable.ic_nexa_lock),
                        contentDescription = null,
                        tint = Color(0xFF34D399),
                        modifier = Modifier.size(32.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "This chat is locked",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = textColor
            )
            Text(
                text = "Use your fingerprint or face to open $chatTitle.",
                fontSize = 13.sp,
                color = subTextColor,
                textAlign = TextAlign.Center
            )

            if (error != null) {
                Text(
                    text = error!!,
                    fontSize = 12.sp,
                    color = Color(0xFFF87171),
                    textAlign = TextAlign.Center
                )
            }

            TextButton(onClick = { tryBiometric() }) {
                Text("Unlock", color = Color(0xFF34D399), fontWeight = FontWeight.SemiBold)
            }
            Box(
                modifier = Modifier
                    .clickable(onClick = onBack)
                    .padding(8.dp)
            ) {
                Text("Back to chats", fontSize = 12.sp, color = subTextColor)
            }
        }
    }
}
