package club.cred.brink

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager

/**
 * iPhone 12-12: a message with an action (Undo) stays at least 20 s while a screen reader or switch control is on, so
 * it can still be reached; spoken confirmations are announced only when one is running.
 */
internal object BrinkAssistiveTiming {
    const val ASSISTIVE_ACTION_MS = 20_000L

    private fun manager(context: Context) = context.applicationContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager

    fun touchExploration(context: Context): Boolean = manager(context)?.isTouchExplorationEnabled == true

    /** TalkBack or Switch Access (or another switch/spoken-feedback service) is running. */
    fun active(context: Context): Boolean {
        val manager = manager(context) ?: return false
        if (!manager.isEnabled) return false
        if (manager.isTouchExplorationEnabled) return true
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { info ->
            val id = info.id.orEmpty().lowercase()
            "switchaccess" in id || info.feedbackType and AccessibilityServiceInfo.FEEDBACK_SPOKEN != 0
        }
    }

    internal fun windowMs(defaultMs: Long, assistive: Boolean, extended: Boolean, recommendedMs: Long): Long =
        maxOf(defaultMs, recommendedMs, if (extended) 30_000L else if (assistive) ASSISTIVE_ACTION_MS else 0L)

    fun undoWindowMs(context: Context, defaultMs: Long): Long {
        val recommended = if (android.os.Build.VERSION.SDK_INT >= 29) manager(context)?.getRecommendedTimeoutMillis(
            defaultMs.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS
        ) else null
        return windowMs(defaultMs, active(context), BrinkExperience.current(context).extendedUndo, recommended?.toLong() ?: 0L)
    }

    /** Speaks [text] only while a screen reader runs. Uses an announcement event: View.announceForAccessibility is deprecated. */
    fun announce(context: Context, text: String) {
        val manager = manager(context) ?: return
        if (!manager.isEnabled || !manager.isTouchExplorationEnabled) return
        @Suppress("DEPRECATION")
        val event = if (android.os.Build.VERSION.SDK_INT >= 30) AccessibilityEvent(AccessibilityEvent.TYPE_ANNOUNCEMENT)
            else AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT)
        event.packageName = context.packageName
        event.className = BrinkAssistiveTiming::class.java.name
        event.text.add(text)
        runCatching { manager.sendAccessibilityEvent(event) }
    }
}

internal val LocalBrinkAssistiveNavigation = compositionLocalOf { false }

/** One set of listeners for the whole window, including changes made via accessibility shortcuts. */
@Composable
internal fun rememberAssistiveNavigation(): Boolean {
    val context = LocalContext.current.applicationContext
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var active by remember(context) { mutableStateOf(BrinkAssistiveTiming.active(context)) }
    LifecycleResumeEffect(manager) {
        fun refresh() { active = BrinkAssistiveTiming.active(context) }
        val enabled = AccessibilityManager.AccessibilityStateChangeListener { refresh() }
        val exploration = AccessibilityManager.TouchExplorationStateChangeListener { refresh() }
        manager?.addAccessibilityStateChangeListener(enabled)
        manager?.addTouchExplorationStateChangeListener(exploration)
        refresh()
        onPauseOrDispose {
            manager?.removeAccessibilityStateChangeListener(enabled)
            manager?.removeTouchExplorationStateChangeListener(exploration)
        }
    }
    return active
}
