package dev.lfm.mobile.tools

import java.util.Calendar

/** Failure a tool reports to the model: an error code, a user-facing reason, and whether the user must act. */
class ToolFailure(val code: String, message: String, val requiresUserAction: Boolean = false) : Exception(message)

/** Successful tool output. [requiresUserAction] marks prepared actions that still need the user (confirm, allow). */
class ToolOutcome(val data: org.json.JSONObject, val requiresUserAction: Boolean = false)

/** Pure helpers behind the Android tools, kept free of Android types so they are unit tested on the JVM. */
object ToolLogic {
    private fun normalize(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Best launcher match for a spoken app name: exact label, then label starting with the query, then containing it.
     * Returns null when nothing matches or when the best tier is ambiguous between different labels.
     */
    fun <T> matchApp(query: String, apps: List<Pair<String, T>>): T? {
        val q = normalize(query)
        if (q.isEmpty()) return null
        val tiers = listOf<(String) -> Boolean>({ it == q }, { it.startsWith(q) }, { q.length >= 3 && it.contains(q) })
        for (tier in tiers) {
            val hits = apps.filter { tier(normalize(it.first)) }
            if (hits.map { normalize(it.first) }.distinct().size == 1) return hits.first().second
            if (hits.isNotEmpty()) return null
        }
        return null
    }

    /** Phone number typed or spoken directly ("082 555 0173", "+27 82..."), else null. */
    fun phoneNumber(contact: String): String? {
        val trimmed = contact.trim()
        if (!Regex("^\\+?[0-9 ()\\-]{3,20}$").matches(trimmed)) return null
        val digits = trimmed.filter { it.isDigit() }
        return if (digits.length >= 3) (if (trimmed.startsWith("+")) "+" else "") + digits else null
    }

    /** E.164-looking number usable in a wa.me link (country code required), else null. */
    fun internationalDigits(number: String): String? =
        if (number.startsWith("+") && number.length in 9..16) number.drop(1) else null

    fun alarmDays(days: List<String>): ArrayList<Int> = ArrayList(days.distinct().map {
        when (it) {
            "mon" -> Calendar.MONDAY
            "tue" -> Calendar.TUESDAY
            "wed" -> Calendar.WEDNESDAY
            "thu" -> Calendar.THURSDAY
            "fri" -> Calendar.FRIDAY
            "sat" -> Calendar.SATURDAY
            "sun" -> Calendar.SUNDAY
            else -> throw ToolFailure("INVALID_ARGUMENTS", "Unknown day $it")
        }
    })

    fun volumeIndex(percent: Int, max: Int): Int = ((percent.coerceIn(0, 100) * max + 50) / 100).coerceIn(0, max)
    fun volumePercent(index: Int, max: Int): Int = if (max <= 0) 0 else (index * 100 + max / 2) / max
}
