package com.nexa.app.core.sms

/**
 * #24 — Dual-SIM failover for the encrypted SMS fallback.
 *
 * `Auto` mode falls back to SMS when Internet is unavailable. On a dual-SIM phone the default SIM
 * may have no balance / no service, so the send fails even though the other SIM works. Android's
 * `SmsManager` result codes are delivered asynchronously, so the planner must be able to answer
 * "should I retry on another SIM, and which one?" without repeating a SIM already tried.
 */
object SmsSendFailover {

    // Failure codes from android.telephony.SmsManager (stable public constants).
    const val ERROR_GENERIC_FAILURE = 1
    const val ERROR_RADIO_OFF = 2
    const val ERROR_NULL_PDU = 3
    const val ERROR_NO_SERVICE = 4
    const val ERROR_LIMIT_EXCEEDED = 5

    /**
     * Failures that a *different* SIM can plausibly fix (no service, radio off, carrier rejected
     * the message, balance/quota exhausted). A NULL_PDU or generic encoding failure is our bug and
     * must not be retried on another SIM.
     */
    fun isRetryableOnAnotherSim(resultCode: Int): Boolean = when (resultCode) {
        ERROR_NO_SERVICE, ERROR_RADIO_OFF, ERROR_LIMIT_EXCEEDED, ERROR_GENERIC_FAILURE -> true
        else -> false
    }

    /**
     * Next subscription to try, in preference order: explicitly preferred -> last used -> system
     * default -> remaining active SIMs. Already-tried subscriptions are skipped.
     */
    fun nextSubscription(
        availableSubscriptionIds: List<Int>,
        preferredSubscriptionId: Int? = null,
        lastUsedSubscriptionId: Int? = null,
        systemDefaultSubscriptionId: Int? = null,
        triedSubscriptionIds: Set<Int> = emptySet()
    ): Int? {
        val ordered = buildList {
            preferredSubscriptionId?.let(::add)
            lastUsedSubscriptionId?.let(::add)
            systemDefaultSubscriptionId?.let(::add)
            addAll(availableSubscriptionIds)
        }
        return ordered.firstOrNull { it !in triedSubscriptionIds }
    }

    /** True when at least one untried SIM remains (i.e. a failover is still possible). */
    fun hasFailoverCandidate(
        availableSubscriptionIds: List<Int>,
        triedSubscriptionIds: Set<Int>
    ): Boolean = availableSubscriptionIds.any { it !in triedSubscriptionIds }
}
