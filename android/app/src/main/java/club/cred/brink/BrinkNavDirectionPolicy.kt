package club.cred.brink

/** Declaration order is visual order. IDs stay stable for saved navigation and shortcuts. */
internal enum class BrinkTab(val id: Int, val label: String) {
    Inbox(0, "Inbox"), UpNext(1, "Up Next"), Playlists(5, "Playlists"),
    Library(2, "Library"), Search(3, "Search"), Profile(4, "Profile");

    val route = "tab:$id"

    companion object {
        val primary = entries.filterNot { it == Profile }
        fun fromId(id: Int): BrinkTab? = entries.firstOrNull { it.id == id }
    }
}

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
    private fun tabIndex(route: String): Int? = route.takeIf { it.startsWith("tab:") }
        ?.removePrefix("tab:")?.toIntOrNull()?.let { BrinkTab.fromId(it)?.ordinal ?: it }
    private fun depth(route: String): Int = when {
        route.startsWith("tab:") -> 0
        route.startsWith("collection:") || route.startsWith("chart:") ||
            route.startsWith("network:") || route == "networks" || route == "profile" -> 1
        route.startsWith("show:") || route == "settings" || route == "schedule" -> 2
        else -> 3
    }
}

internal fun BrinkNavDirection.physicalSign(rtl: Boolean): Int = logicalSign * if (rtl) -1 else 1
