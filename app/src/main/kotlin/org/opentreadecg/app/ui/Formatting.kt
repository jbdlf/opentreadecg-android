package org.opentreadecg.app.ui

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Locale-independent number formatting, so the screen always matches the exported files.
 * Missing or meaningless values become [NO_VALUE].
 */
object Formatting {
    const val NO_VALUE = "–"
    private const val SLOWEST_PACE_SEC = 99 * 60 + 59
    private const val MIN_PACE_DISTANCE_M = 10.0

    /** `mm:ss`, or `h:mm:ss` from one hour. */
    fun duration(ms: Long): String {
        val total = ms.coerceAtLeast(0) / 1000
        val hours = total / 3600
        val minutes = total / 60 % 60
        val seconds = total % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    /** `m:ss` per kilometre. A stopped or barely moving belt has no useful pace. */
    fun pace(secPerKm: Double?): String {
        if (secPerKm == null || !secPerKm.isFinite() || secPerKm <= 0) return NO_VALUE
        val total = secPerKm.roundToLong()
        if (total > SLOWEST_PACE_SEC) return NO_VALUE
        return String.format(Locale.US, "%d:%02d", total / 60, total % 60)
    }

    fun averagePaceSecPerKm(timerMs: Long, distanceM: Double): Double? =
        if (timerMs > 0 && distanceM >= MIN_PACE_DISTANCE_M) timerMs / distanceM else null

    fun speed(kmh: Double?): String = decimal(kmh, 1)

    fun distanceKm(meters: Double?): String = decimal(meters?.div(1000), 2)

    fun incline(percent: Double?): String = decimal(percent, 1)

    fun rr(ms: Double?): String = decimal(ms?.takeIf { it > 0 }, 0)

    fun whole(value: Double?): String = decimal(value, 0)

    fun factor(value: Double): String =
        String.format(Locale.US, "%.3f", value).trimEnd('0').trimEnd('.')

    /** Accepts both decimal separators. Null unless it is an incline factor the core supports. */
    fun parseInclineFactor(text: String): Double? =
        text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.01..5.0 }

    /** Groups digits with a thin space, because `40,560` reads as a decimal in Portuguese. */
    fun count(value: Long): String = String.format(Locale.US, "%,d", value).replace(',', '\u202F')

    private fun decimal(value: Double?, digits: Int): String {
        if (value == null || !value.isFinite()) return NO_VALUE
        // Avoids "-0.0" for tiny negative values.
        val smallest = if (digits == 0) 0.5 else if (digits == 1) 0.05 else 0.005
        return String.format(Locale.US, "%.${digits}f", if (abs(value) < smallest) 0.0 else value)
    }
}
