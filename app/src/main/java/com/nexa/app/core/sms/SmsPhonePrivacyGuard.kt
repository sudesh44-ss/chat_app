package com.nexa.app.core.sms

/**
 * Phone-number privacy guard for the encrypted SMS fallback.
 *
 * NEXA lets two people connect through an NX-ID or a QR code without ever exchanging phone
 * numbers. Carrier SMS still has to be addressed to a real MSISDN, so the number must come from
 * one of exactly two permitted sources:
 *
 *  1. it is already saved in the device address book ([ContactVisibilityResolver] match), or
 *  2. the peer explicitly shared it with this device.
 *
 * A hidden / unshared number must never be used to route an SMS — not even when the UI happens to
 * hold a stale value — otherwise sending an SMS would silently leak the peer's phone number to the
 * carrier and back to the sender.
 *
 * This guard is pure (no Android, no database) so it is the single, unit-testable source of truth
 * used by both `SmsEligibilityEvaluator` and `SmsFallbackRepositoryImpl`.
 */
object SmsPhonePrivacyGuard {

    /** Exact status line shown when the peer has a number but has not shared it. */
    const val PHONE_NOT_SHARED_MESSAGE =
        "SMS unavailable · Phone number not shared. Ask this contact to share their number, or save it in your contacts."

    /** Status line used when no number exists at all. */
    const val PHONE_NOT_AVAILABLE_MESSAGE =
        "SMS unavailable · No phone number available for this contact."

    /**
     * Outcome of resolving the carrier destination.
     *
     * @param permittedNumber the only number that may be handed to `SmsManager`, or null when SMS
     *        must stay disabled.
     * @param blockedByPrivacy true when a stored number exists but is hidden (not shared / not in
     *        the local address book), so the UI can display the precise privacy reason.
     */
    data class Resolution(
        val permittedNumber: String?,
        val blockedByPrivacy: Boolean
    ) {
        val isPermitted: Boolean get() = !permittedNumber.isNullOrBlank()
    }

    /**
     * Resolves the destination number that may actually be used for SMS.
     *
     * @param permittedNumber number already vetted by [ContactVisibilityResolver] (preferred source).
     * @param explicitNumber caller-supplied value (UI state, retry, scheduled dispatch).
     * @param storedNumber raw number stored on the contact row, if any.
     * @param isPhoneInLocalAddressBook contact row flag.
     * @param isPhoneSharedByPeer contact row flag.
     */
    fun resolve(
        permittedNumber: String?,
        explicitNumber: String?,
        storedNumber: String? = permittedNumber,
        isPhoneInLocalAddressBook: Boolean = false,
        isPhoneSharedByPeer: Boolean = false
    ): Resolution {
        val permitted = permittedNumber?.trim()?.takeIf { it.isNotEmpty() }
        val explicit = explicitNumber?.trim()?.takeIf { it.isNotEmpty() }
        val stored = storedNumber?.trim()?.takeIf { it.isNotEmpty() }

        // No number was permitted by the visibility resolver: SMS stays disabled, regardless of
        // any stale value the caller may still be holding.
        if (permitted == null) {
            return Resolution(
                permittedNumber = null,
                blockedByPrivacy = stored != null &&
                    !isPhoneInLocalAddressBook &&
                    !isPhoneSharedByPeer
            )
        }

        if (explicit == null) {
            return Resolution(permitted, blockedByPrivacy = false)
        }

        // An explicit value is only trusted when it is exactly the same subscriber number that the
        // visibility resolver already permitted. Different numbers are rejected so a typed value
        // can never redirect an encrypted message to an unverified recipient.
        return if (numbersMatch(permitted, explicit)) {
            Resolution(explicit, blockedByPrivacy = false)
        } else {
            Resolution(null, blockedByPrivacy = false)
        }
    }

    /** True when [storedNumber] is hidden by privacy rules and therefore must not be used. */
    fun isHiddenNumber(
        storedNumber: String?,
        isPhoneInLocalAddressBook: Boolean,
        isPhoneSharedByPeer: Boolean
    ): Boolean {
        val stored = storedNumber?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return stored.isNotEmpty() && !isPhoneInLocalAddressBook && !isPhoneSharedByPeer
    }

    /**
     * Country-code tolerant comparison: compares the last 10 significant digits when both values
     * are long enough, otherwise falls back to exact digit equality.
     */
    fun numbersMatch(a: String?, b: String?): Boolean {
        val digitsA = a?.filter { it.isDigit() }.orEmpty()
        val digitsB = b?.filter { it.isDigit() }.orEmpty()
        if (digitsA.isEmpty() || digitsB.isEmpty()) return false
        if (digitsA == digitsB) return true
        return if (digitsA.length >= 10 && digitsB.length >= 10) {
            digitsA.takeLast(10) == digitsB.takeLast(10)
        } else {
            false
        }
    }
}
