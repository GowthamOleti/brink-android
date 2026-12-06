package club.cred.brink

internal val brinkPlayPaywall: BrinkPaywallContent? = null

// No paywall in these builds, so nothing locks.
internal const val brinkPlusLocksFeatures: Boolean = false

internal val brinkPlusAccessMonitor: (@androidx.compose.runtime.Composable () -> Unit)? = null
