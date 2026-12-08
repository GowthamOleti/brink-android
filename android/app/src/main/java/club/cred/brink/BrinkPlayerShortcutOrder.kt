package club.cred.brink

/** Device-local presentation preference; unavailable actions return when a supporting episode plays. */
internal object BrinkPlayerShortcutOrder {
    val defaults = listOf(BrinkPlayerButton.Like, BrinkPlayerButton.Speed, BrinkPlayerButton.Bookmark,
        BrinkPlayerButton.Sleep, BrinkPlayerButton.Share, BrinkPlayerButton.Transcript)
    val choices = defaults + listOf(BrinkPlayerButton.Chapters, BrinkPlayerButton.Download, BrinkPlayerButton.Show)

    fun decode(raw: String?): List<BrinkPlayerButton> =
        BrinkOrderedChoices.decode(raw, defaults).filter { it in choices }

    fun visible(order: List<BrinkPlayerButton>, enabled: (BrinkPlayerButton) -> Boolean): List<BrinkPlayerButton> =
        order.filter(enabled)

    fun toggle(order: List<BrinkPlayerButton>, button: BrinkPlayerButton, enabled: Boolean): List<BrinkPlayerButton> =
        if (button !in choices) order else if (enabled && button !in order) order + button
        else if (!enabled) order - button else order
}
