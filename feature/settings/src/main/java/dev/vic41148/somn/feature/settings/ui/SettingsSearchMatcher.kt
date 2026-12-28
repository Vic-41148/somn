package dev.vic41148.somn.feature.settings.ui

/**
 * Bidirectional settings-search match: a keyword matches when it contains the
 * query ("lic" finds "license") or when the query contains the keyword
 * ("licenses" finds "license", "streaks" finds "streak"). The one-direction
 * version silently failed every natural query longer than its keyword.
 */
internal fun settingsKeywordMatches(keyword: String, query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    if (keyword.isEmpty()) return false
    return keyword.contains(needle, ignoreCase = true) ||
        needle.contains(keyword, ignoreCase = true)
}
