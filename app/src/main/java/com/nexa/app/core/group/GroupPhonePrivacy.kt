package com.nexa.app.core.group

/**
 * Phone-number privacy for group surfaces.
 *
 * Group member lists, message headers and info sheets must never leak a member's phone number unless
 * the *viewer* has explicitly saved that member in their local address book or the member explicitly
 * shared the number. Everyone else sees only the 3-tier display name and the NX-ID.
 */
object GroupPhonePrivacy {

    private val PHONE_LIKE = Regex("^[+]?[0-9\\s().-]{7,}$")

    data class MemberRecord(
        val nxId: String,
        val displayName: String,
        val phoneNumber: String? = null,
        val phoneNumberSharedExplicitly: Boolean = false
    )

    data class MemberView(
        val nxId: String,
        val displayName: String,
        val phoneNumber: String?,
        val phoneVisible: Boolean,
        val subtitle: String
    )

    /**
     * @param savedContactNxIds NX-IDs already present in the viewer's local ContactsContract book.
     * @param sharedNxIds members who explicitly chose to share their number with this group.
     */
    fun sanitizeMember(
        member: MemberRecord,
        viewerNxId: String,
        savedContactNxIds: Set<String> = emptySet(),
        sharedNxIds: Set<String> = emptySet()
    ): MemberView {
        val isSelf = member.nxId == viewerNxId
        val visible = isSelf ||
            member.phoneNumberSharedExplicitly ||
            savedContactNxIds.contains(member.nxId) ||
            sharedNxIds.contains(member.nxId)

        val rawName = member.displayName.trim()
        val safeName = when {
            rawName.isEmpty() -> fallbackName(member.nxId)
            // A contact name that is literally a phone number must not leak it.
            PHONE_LIKE.matches(rawName) && !visible -> fallbackName(member.nxId)
            else -> rawName
        }

        return MemberView(
            nxId = member.nxId,
            displayName = safeName,
            phoneNumber = if (visible) member.phoneNumber?.takeIf { it.isNotBlank() } else null,
            phoneVisible = visible,
            subtitle = member.nxId
        )
    }

    fun sanitizeMembers(
        members: List<MemberRecord>,
        viewerNxId: String,
        savedContactNxIds: Set<String> = emptySet(),
        sharedNxIds: Set<String> = emptySet()
    ): List<MemberView> = members.map { sanitizeMember(it, viewerNxId, savedContactNxIds, sharedNxIds) }

    /**
     * Returns true when [text] contains the raw digits of [phoneNumber] - used by tests / guards to
     * assert that a rendered group header never embeds a hidden number.
     */
    fun leaksPhoneNumber(text: String, phoneNumber: String?): Boolean {
        val digits = phoneNumber.orEmpty().filter { it.isDigit() }
        if (digits.length < 7) return false
        val haystack = text.filter { it.isDigit() }
        return haystack.contains(digits)
    }

    private fun fallbackName(nxId: String): String =
        if (nxId.isBlank()) "Nexa Member" else "Member ${nxId.takeLast(4)}"
}
