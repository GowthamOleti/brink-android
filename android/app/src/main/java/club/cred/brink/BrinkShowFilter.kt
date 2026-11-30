package club.cred.brink

import androidx.annotation.StringRes

/**
 * Show page filter pills. [key] is what the episode query, page memory and selection state use; [label] is display
 * only, so a translated pill never changes which episodes a filter selects. The filters used to be keyed by their
 * English labels, which kept them out of translation.
 */
internal enum class BrinkShowFilter(val key: String, @StringRes val label: Int) {
    Episodes("Episodes", R.string.brink_ui_episodes_83f972),
    InProgress("In progress", R.string.brink_ui_in_progress_c1f88e),
    Liked("Liked", R.string.brink_library_liked),
    Completed("Completed", R.string.brink_show_filter_completed),
    Archived("Archived", R.string.brink_show_filter_archived),
}
