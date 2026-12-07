package com.nexa.app.core.group.nexa

sealed class PersonaValidation {
    data class Valid(val nickname: String) : PersonaValidation()
    data class Invalid(val reason: String) : PersonaValidation()
}

/**
 * Per-group identity persona. A nickname is stored per `(groupId, nxId)` and is only
 * resolved locally on each member's device, so the global NEXA profile never changes
 * and the phone number is never part of the persona.
 */
object GroupPersonaPolicy {

    const val MAX_NICKNAME_LENGTH = 32
    private val ZERO_WIDTH = Regex("[\\u200B-\\u200D\\uFEFF]")

    fun overrideKey(groupId: String, nxId: String): String = "$groupId|$nxId"

    fun sanitize(raw: String): String =
        ZERO_WIDTH.replace(raw, "")
            .trim()
            .replace(Regex("\\s+"), " ")
            .take(MAX_NICKNAME_LENGTH)

    fun validate(raw: String): PersonaValidation {
        val cleaned = sanitize(raw)
        if (cleaned.isEmpty()) return PersonaValidation.Valid("")
        if (cleaned.length > MAX_NICKNAME_LENGTH) {
            return PersonaValidation.Invalid("nickname is longer than $MAX_NICKNAME_LENGTH characters")
        }
        if (cleaned.any(Char::isISOControl)) {
            return PersonaValidation.Invalid("nickname contains control characters")
        }
        if (cleaned.startsWith("@")) {
            return PersonaValidation.Invalid("nickname must not look like a mention")
        }
        val phoneLike = cleaned.filter(Char::isDigit)
        if (phoneLike.length >= 10 && (cleaned.startsWith("+") || phoneLike.length == cleaned.length)) {
            return PersonaValidation.Invalid("nickname must not expose a phone number")
        }
        return PersonaValidation.Valid(cleaned)
    }

    /**
     * Returns the nickname that should be rendered inside [groupId].
     *
     * @param overrides keyed by [overrideKey]; blank values mean "use global name".
     */
    fun resolve(
        groupId: String,
        nxId: String,
        overrides: Map<String, String>,
        globalName: String
    ): String {
        val selected = overrides[overrideKey(groupId, nxId)]
            ?.let { sanitize(it) }
            ?.takeIf { it.isNotEmpty() }
            ?: globalName.trim()
        return selected.ifBlank { "NEXA User" }
    }

    fun setOverride(
        overrides: MutableMap<String, String>,
        groupId: String,
        nxId: String,
        rawNickname: String
    ): Boolean {
        if (groupId.isBlank() || nxId.isBlank()) return false
        return when (val validation = validate(rawNickname)) {
            is PersonaValidation.Invalid -> false
            is PersonaValidation.Valid -> {
                val key = overrideKey(groupId, nxId)
                if (validation.nickname.isEmpty()) overrides.remove(key)
                else overrides[key] = validation.nickname
                true
            }
        }
    }

    fun clearOverride(overrides: MutableMap<String, String>, groupId: String, nxId: String) {
        overrides.remove(overrideKey(groupId, nxId))
    }
}
