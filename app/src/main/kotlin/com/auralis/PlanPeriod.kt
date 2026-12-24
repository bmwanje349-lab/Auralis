package com.auralis

/** Puts Google Play's period codes (P1M, P30D, P1Y) into words. */
internal object PlanPeriod {
    private val code = Regex("P(\\d+)([DWMY])")

    /** "1 month", "30 days", "2 weeks"; null for a code this does not know. */
    fun words(period: String): String? {
        val match = code.matchEntire(period) ?: return null
        val number = match.groupValues[1].toIntOrNull() ?: return null
        val unit = when (match.groupValues[2]) {
            "D" -> "day"
            "W" -> "week"
            "M" -> "month"
            else -> "year"
        }
        return "$number $unit" + if (number == 1) "" else "s"
    }

    /** How often a price is charged: "a month", "a year", "every 3 months". */
    fun every(period: String): String {
        val words = words(period) ?: return "each period"
        return if (words.startsWith("1 ")) "a " + words.removePrefix("1 ") else "every $words"
    }
}
