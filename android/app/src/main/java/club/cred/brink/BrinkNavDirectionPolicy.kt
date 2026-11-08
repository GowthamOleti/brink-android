package club.cred.brink

/** Navigation direction follows the visited ancestor path, independently of retained page UI state. */
internal enum class BrinkNavDirection(val logicalSign: Int) { Forward(1), Back(-1), None(0) }
internal data class BrinkNavDestination(val route: String, val direction: BrinkNavDirection)

internal class BrinkNavDirectionPolicy(initialRoute: String? = null) {
    companion object {
        const val MAX_HISTORY = 16
        fun restore(routes: List<String>): BrinkNavDirectionPolicy = BrinkNavDirectionPolicy().apply {
            routes.takeLast(MAX_HISTORY).forEach { navigate(it) }
        }
    }
    private val history = ArrayDeque<String>().apply { initialRoute?.let(::addLast) }
    fun navigate(route: String): BrinkNavDirection {
        val previous = history.lastOrNull()
        if (previous == route) return BrinkNavDirection.None
        val ancestor = route in history
        val previousTab = previous?.let(::tabIndex)
        val nextTab = tabIndex(route)
        val direction = when {
            previous == null -> BrinkNavDirection.None
            previousTab != null && nextTab != null -> if (nextTab < previousTab) BrinkNavDirection.Back else BrinkNavDirection.Forward
            ancestor -> BrinkNavDirection.Back
            depth(route) < depth(previous) -> BrinkNavDirection.Back
            else -> BrinkNavDirection.Forward
        }
        if (ancestor) while (history.lastOrNull() != route) history.removeLast()
        else {
            // A new shallower destination leaves the old detail branch. Its pages may stay in
            // the UI cache, but reopening them from the new root is forward navigation.
            while (history.lastOrNull()?.let { depth(it) > depth(route) } == true) history.removeLast()
            history.addLast(route)
            while (history.size > MAX_HISTORY) history.removeFirst()
        }
        return direction
    }
    internal fun snapshot(): List<String> = history.toList()
    private fun tabIndex(route: String): Int? = route.takeIf { it.startsWith("tab:") }?.removePrefix("tab:")?.toIntOrNull()
    private fun depth(route: String): Int = when {
        route.startsWith("tab:") -> 0
        route.startsWith("collection:") || route == "profile" -> 1
        route.startsWith("show:") || route == "settings" -> 2
        else -> 3
    }
}

internal fun BrinkNavDirection.physicalSign(rtl: Boolean): Int = logicalSign * if (rtl) -1 else 1
