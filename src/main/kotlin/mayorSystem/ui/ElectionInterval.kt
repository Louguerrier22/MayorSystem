package mayorSystem.ui

import mayorSystem.MayorPlugin
import mayorSystem.config.SystemGateOption
import java.time.Duration
import java.time.Instant
import java.util.Locale

internal fun MayorPlugin.clockLabel(now: Instant, term: Int, open: Boolean, locale: Locale): String {
    val remaining = termService.electionTimeLeft(now, term, open)
    val key = when {
        settings.isDisabled(SystemGateOption.SCHEDULE) -> "disabled"
        settings.isPaused(SystemGateOption.SCHEDULE) -> "paused"
        remaining == null -> "manual"
        open -> "closes"
        else -> "opens"
    }
    val values = remaining?.let { mapOf("time" to electionInterval(it)) }.orEmpty()
    return guiTexts.get("menus.main.clock.$key", values, locale)
}

internal fun electionInterval(remaining: Duration): String {
    val seconds = remaining.seconds.coerceAtLeast(1)
    val minutes = seconds / 60
    val hours = minutes / 60
    return when {
        hours >= 24 -> "${hours / 24}d ${hours % 24}h"
        hours > 0 -> "${hours}h ${minutes % 60}m"
        minutes > 0 -> "${minutes}m ${seconds % 60}s"
        else -> "${seconds}s"
    }
}
