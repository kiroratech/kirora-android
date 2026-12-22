package com.kirora.androidsdk.inapp

import java.util.Calendar
import java.util.TimeZone

/**
 * ISO 8601 date-times as Kirora sends them (`2026-12-20T10:00:00.000Z`, or with an offset such
 * as `+01:00`). `java.time` needs API 26, so the SDK reads them itself.
 */
internal object IsoTime {
    private val PATTERN = Regex(
        "^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?(Z|[+-]\\d{2}:\\d{2})$",
        RegexOption.IGNORE_CASE
    )

    /** Epoch milliseconds, or null when [text] is not such a date-time. */
    fun parse(text: String?): Long? {
        val match = PATTERN.matchEntire(text ?: return null) ?: return null
        val (year, month, day, hour, minute, second, fraction, zone) = match.destructured
        val months = month.toInt()
        val days = day.toInt()
        val hours = hour.toInt()
        val minutes = minute.toInt()
        val seconds = second.toInt()
        if (months !in 1..12 || days !in 1..31 || hours > 23 || minutes > 59 || seconds > 59) return null
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            isLenient = false
            set(year.toInt(), months - 1, days, hours, minutes, seconds)
        }
        val millis = try {
            calendar.timeInMillis
        } catch (_: IllegalArgumentException) {
            // A day the month doesn't have, such as 31 April.
            return null
        }
        val fractionMs = if (fraction.isEmpty()) 0 else fraction.padEnd(3, '0').substring(0, 3).toInt()
        val offsetMs = if (zone.equals("Z", ignoreCase = true)) {
            0L
        } else {
            val sign = if (zone[0] == '-') -1 else 1
            val offsetHours = zone.substring(1, 3).toInt()
            val offsetMinutes = zone.substring(4, 6).toInt()
            if (offsetHours > 23 || offsetMinutes > 59) return null
            sign * (offsetHours * 3_600_000L + offsetMinutes * 60_000L)
        }
        return millis + fractionMs - offsetMs
    }
}
