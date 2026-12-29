package com.stavemusic.player.ui.util

/**
 * Formats an Italian count with proper singular/plural agreement (e.g. "1 brano" vs "2 brani").
 */
fun formatItalianCount(count: Int, singular: String, plural: String): String =
    "$count ${if (count == 1) singular else plural}"

/**
 * Formats a compact overflow track summary in Italian (e.g. "+ 1 altro brano" vs "+ altri 5 brani").
 */
fun formatRemainingItalianTracks(remaining: Int): String =
    if (remaining == 1) "+ 1 altro brano" else "+ altri $remaining brani"

/**
 * Formats compact chart minutes for daily listening bars without showing "0m" for active sub-minute sessions.
 */
fun formatCompactMinutesLabel(seconds: Long): String = when {
    seconds <= 0L -> ""
    seconds < 60L -> "<1m"
    else -> "${seconds / 60}m"
}
