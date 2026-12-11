package com.auralis

import java.text.Normalizer
import java.util.Locale

// Every country the listener can choose on the Discover page, and finding one by typing.
// Plain Kotlin so it can be tested without a phone.

internal class Country(val code: String, val name: String, val continent: String)

internal object Countries {
    /** Codes in the standard that nobody lives in, so there is no one to pick them. */
    private val uninhabited = setOf("AQ", "BV", "GS", "HM", "TF", "UM")

    fun name(code: String): String {
        val upper = code.uppercase()
        if (upper == "XK") return "Kosovo"
        return Locale("", upper).getDisplayCountry(Locale.ENGLISH).ifBlank { upper }
    }

    /** All countries and territories, in alphabetical order. */
    val all: List<Country> by lazy {
        (Locale.getISOCountries().toList() + "XK").distinct()
            .filter { it !in uninhabited }
            .map { it.lowercase() }
            .map { Country(it, name(it), Regions.of(it)?.place.orEmpty()) }
            .sortedBy { fold(it.name) }
    }

    /** Other names people type for a country. */
    private val aliases: Map<String, List<String>> = mapOf(
        "ae" to listOf("uae", "emirates", "dubai", "abu dhabi"),
        "ba" to listOf("bosnia"),
        "bo" to listOf("bolivia"),
        "cd" to listOf("drc", "dr congo", "democratic republic of congo", "democratic republic of the congo",
            "congo kinshasa", "zaire"),
        "cg" to listOf("republic of the congo", "congo brazzaville"),
        "ci" to listOf("ivory coast", "cote divoire"),
        "cv" to listOf("cape verde", "cabo verde"),
        "cz" to listOf("czech republic", "czechia"),
        "gb" to listOf("uk", "britain", "great britain", "england", "scotland", "wales", "northern ireland"),
        "gm" to listOf("the gambia"),
        "hk" to listOf("hong kong"),
        "ir" to listOf("persia"),
        "kp" to listOf("north korea", "dprk"),
        "kr" to listOf("south korea", "korea"),
        "la" to listOf("laos"),
        "mk" to listOf("macedonia", "north macedonia"),
        "mm" to listOf("burma", "myanmar"),
        "mo" to listOf("macau", "macao"),
        "nl" to listOf("holland", "netherlands"),
        "ps" to listOf("palestine"),
        "ru" to listOf("russia"),
        "sz" to listOf("swaziland", "eswatini"),
        "tl" to listOf("east timor", "timor leste"),
        "tr" to listOf("turkey", "turkiye"),
        "us" to listOf("usa", "us", "america", "united states of america"),
        "va" to listOf("vatican", "holy see"),
        "vn" to listOf("vietnam", "viet nam")
    )

    private val marks = Regex("\\p{Mn}+")
    private val others = Regex("[^\\p{L}\\p{N}]+")

    /** Lower case, without accents or punctuation; "&" reads as "and" and "St." as "Saint". */
    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "").lowercase()
            .replace("&", " and ").replace("’", "").replace("'", "")
            .replace(others, " ").trim()
            .split(' ').joinToString(" ") { if (it == "st") "saint" else it }

    /** True when every typed word begins a word of [name], in order. */
    private fun wordsStart(name: String, typed: List<String>): Boolean {
        val words = name.split(' ')
        var at = 0
        for (part in typed) {
            while (at < words.size && !words[at].startsWith(part)) at++
            if (at == words.size) return false
            at++
        }
        return true
    }

    /** How well [country] answers what was typed; lower is better, null is not at all. */
    private fun rank(country: Country, typed: String, parts: List<String>): Int? {
        val name = fold(country.name)
        val other = aliases[country.code].orEmpty().map(::fold)
        return when {
            name == typed || typed in other -> 0
            name.startsWith(typed) -> 1
            other.any { it.startsWith(typed) } -> 2
            wordsStart(name, parts) -> 3
            other.any { wordsStart(it, parts) } -> 4
            typed == country.code -> 5
            // Typing a continent lists its countries.
            typed.length >= 3 && wordsStart(fold(country.continent), parts) -> 6
            else -> null
        }
    }

    /** The countries that match [query], best first. Everything when nothing is typed. */
    fun search(query: String, from: List<Country> = all): List<Country> {
        val typed = fold(query)
        if (typed.isEmpty()) return from
        val parts = typed.split(' ')
        val found = from.mapNotNull { c -> rank(c, typed, parts)?.let { c to it } }
            .sortedBy { it.second }.map { it.first }
        // Nothing begins that way: allow the letters anywhere in a name, such as "stan".
        if (found.isEmpty() && typed.length >= 3) return from.filter { typed in fold(it.name) }
        return found
    }
}
