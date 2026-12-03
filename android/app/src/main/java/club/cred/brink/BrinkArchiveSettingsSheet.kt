package club.cred.brink

// The auto-archive choices are edited in Settings (BrinkSettingsChoice); only their labels live here.

internal fun brinkPlayedRetentionLabel(value: BrinkArchivePlayed): String = when (value) {
    BrinkArchivePlayed.Never -> "Never"
    BrinkArchivePlayed.AfterPlaying -> "After playing"
    BrinkArchivePlayed.Hours24 -> "After 24 hours"
    BrinkArchivePlayed.Days2 -> "After 2 days"
    BrinkArchivePlayed.Week1 -> "After 1 week"
}
internal fun brinkInactiveRetentionLabel(value: BrinkArchiveInactive): String = when (value) {
    BrinkArchiveInactive.Never -> "Never"
    BrinkArchiveInactive.Hours24 -> "After 24 hours"
    BrinkArchiveInactive.Days2 -> "After 2 days"
    BrinkArchiveInactive.Week1 -> "After 1 week"
    BrinkArchiveInactive.Weeks2 -> "After 2 weeks"
    BrinkArchiveInactive.Days30 -> "After 30 days"
    BrinkArchiveInactive.Days90 -> "After 90 days"
}
