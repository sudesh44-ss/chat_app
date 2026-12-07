package com.nexa.app.core.group

/**
 * Pure helpers for the @mention autocomplete in group composers.
 *
 * The mention token starts at a `@` that follows whitespace (or begins the text) and runs to the
 * end of the input with no spaces — so typing "@ra" suggests "Rahul" and "@rahul how are you"
 * no longer shows suggestions.
 */
object MentionAutocomplete {

    data class Query(val startIndex: Int, val text: String)

    fun currentQuery(input: String): Query? {
        if (input.isEmpty()) return null
        val at = input.lastIndexOf('@')
        if (at < 0) return null
        if (at > 0 && !input[at - 1].isWhitespace()) return null
        val token = input.substring(at + 1)
        if (token.any { it.isWhitespace() }) return null
        // An email-like "a@b" is already excluded by the whitespace check above.
        return Query(startIndex = at, text = token)
    }

    /** Replaces the half-typed token with "@DisplayName " and keeps any later text. */
    fun apply(input: String, query: Query, displayName: String): String {
        val handle = displayName.trim().replace(" ", "")
        if (handle.isEmpty()) return input
        val prefix = input.substring(0, query.startIndex)
        val remainder = input.substring(query.startIndex + 1 + query.text.length)
        return prefix + "@" + handle + " " + remainder.trimStart()
    }

    /** Display name -> compact handle used in the sent text ("Rahul Kumar" -> "@RahulKumar"). */
    fun handleFor(displayName: String): String = "@" + displayName.trim().replace(" ", "")
}
