package com.nexa.app.core.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat

/**
 * Scenario 24 (dual-SIM) — enumerates active SIM subscriptions for the SMS failover path.
 *
 * NEXA deliberately does not declare `READ_PHONE_STATE` (zero-permission SMS fallback). Without the
 * permission Android returns no subscription list, so this returns empty and
 * [com.nexa.app.data.remote.sms.NexaDataSmsSender] keeps using the system default SIM exactly as
 * before. On builds/profiles that do grant the permission, the sender automatically retries a failed
 * send on the other active SIM.
 */
object SmsSimEnumerator {

    fun hasPhoneStatePermission(context: Context): Boolean = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_PHONE_STATE
    ) == PackageManager.PERMISSION_GRANTED

    fun activeSubscriptionIds(context: Context): List<Int> {
        if (!hasPhoneStatePermission(context)) return emptyList()
        val manager = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        return runCatching {
            manager.activeSubscriptionInfoList.orEmpty()
                .mapNotNull { info -> info.subscriptionId.takeIf { id -> id >= 0 } }
        }.getOrDefault(emptyList())
    }

    fun defaultSmsSubscriptionId(context: Context): Int? {
        if (!hasPhoneStatePermission(context)) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val id = runCatching { SubscriptionManager.getDefaultSmsSubscriptionId() }.getOrNull() ?: return null
        return id.takeIf { it >= 0 }
    }
}
