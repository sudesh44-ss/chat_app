package com.nexa.app.core.group.nexa

import java.util.Locale

enum class GroupVaultItemKind { TEXT, FILE, LINK }

data class GroupVaultItem(
    val itemId: String,
    val title: String,
    val kind: GroupVaultItemKind,
    val tags: Set<String> = emptySet(),
    val createdAtEpochMs: Long = 0L
)

/**
 * Smart `#Tag` vault used by "Shared Media & Files". Tags are derived locally from the
 * message/file caption, so no server-side indexing (and no cloud metadata leak) occurs.
 */
object GroupTagVault {

    const val MAX_TAG_LENGTH = 32
    private val TAG_REGEX = Regex("#([\\p{L}\\p{N}\\p{M}_]{1,$MAX_TAG_LENGTH})")
    private val TAG_SANITIZER = Regex("[^\\p{L}\\p{N}\\p{M}_]")

    fun extractTags(text: String?): Set<String> {
        if (text.isNullOrBlank()) return emptySet()
        return TAG_REGEX.findAll(text)
            .mapNotNull { normalize(it.groupValues[1]) }
            .toSet()
    }

    fun normalize(rawTag: String): String? {
        val cleaned = rawTag.trim().removePrefix("#").lowercase(Locale.ROOT)
        if (cleaned.isEmpty() || cleaned.length > MAX_TAG_LENGTH) return null
        if (TAG_SANITIZER.containsMatchIn(cleaned)) return null
        return cleaned
    }

    /** Adds tags found in the title plus an optional caption/body. */
    fun autoIndex(item: GroupVaultItem, extraText: String? = null): GroupVaultItem {
        val discovered = buildSet {
            addAll(extractTags(item.title))
            addAll(extractTags(extraText))
            item.tags.forEach { normalize(it)?.let(::add) }
        }
        return item.copy(tags = discovered)
    }

    fun filterByTag(items: List<GroupVaultItem>, tag: String): List<GroupVaultItem> {
        val normalized = normalize(tag) ?: return emptyList()
        return items.filter { item -> item.tags.any { normalize(it) == normalized } }
            .sortedByDescending { it.createdAtEpochMs }
    }

    /** Smart folders: one entry per tag with the newest items first. */
    fun folders(items: List<GroupVaultItem>): Map<String, List<GroupVaultItem>> {
        val buckets = LinkedHashMap<String, MutableList<GroupVaultItem>>()
        for (item in items) {
            for (tag in item.tags.mapNotNull(::normalize)) {
                buckets.getOrPut(tag) { mutableListOf() }.add(item)
            }
        }
        return buckets.entries
            .sortedBy { it.key }
            .associate { (tag, bucket) ->
                tag to bucket.distinctBy { it.itemId }.sortedByDescending { it.createdAtEpochMs }
            }
    }

    fun topTags(items: List<GroupVaultItem>, limit: Int = 5): List<Pair<String, Int>> {
        if (limit <= 0) return emptyList()
        val counts = HashMap<String, Int>()
        items.forEach { item ->
            item.tags.mapNotNull(::normalize).distinct().forEach { tag ->
                counts[tag] = (counts[tag] ?: 0) + 1
            }
        }
        return counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { it.key to it.value }
    }
}
