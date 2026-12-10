package com.auralis

import java.text.Normalizer

private val marks = Regex("\\p{Mn}+")
private val spaces = Regex("\\s+")

/** Lower case without accents, so "beyonce" finds "Beyoncé". */
internal fun foldTitle(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFD).replace(marks, "").lowercase().trim()

/**
 * Searches song titles only. Titles that start with what was typed come first, then titles with a
 * word that starts with it, then titles that contain it, then titles that have all the typed words.
 * Each group is in alphabetical order. [titles] pairs every item with its [foldTitle].
 */
internal fun <T> searchTitles(titles: List<Pair<T, String>>, typed: String): List<T> {
    val query = foldTitle(typed)
    if (query.isEmpty()) return emptyList()
    val words = query.split(spaces)
    fun rank(title: String): Int = when {
        title.startsWith(query) -> 0
        title.indices.any { it > 0 && !title[it - 1].isLetterOrDigit() && title.startsWith(query, it) } -> 1
        query in title -> 2
        words.all { it in title } -> 3
        else -> -1
    }
    return titles.map { Triple(it.first, it.second, rank(it.second)) }
        .filter { it.third >= 0 }
        .sortedWith(compareBy({ it.third }, { it.second }))
        .map { it.first }
}
