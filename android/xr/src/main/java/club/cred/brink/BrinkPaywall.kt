package club.cred.brink

// Play Billing and RevenueCat are phone-only for now; the XR build ships without the paywall, like TV.
internal val brinkPlayPaywall: BrinkPaywallContent? = null

// No paywall, so nothing locks.
internal const val brinkPlusLocksFeatures: Boolean = false

internal val brinkPlusAccessMonitor: (@androidx.compose.runtime.Composable () -> Unit)? = null
