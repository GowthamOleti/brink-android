package club.cred.brink

import java.util.Locale

internal fun durationSeconds(value: String): Long = value.split(':').fold(0L) { total, part ->
    total * 60 + (part.toLongOrNull() ?: 0L).coerceAtLeast(0)
}

internal fun timestamp(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

internal fun toggle(set: Set<String>, id: String): Set<String> = if (id in set) set - id else set + id
