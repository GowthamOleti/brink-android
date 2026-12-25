package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkTranscriptReadingStyleTest {
    @Test fun timedPhrasesKeepSeekWithoutLinkColorOrUnderline() {
        val paragraph = BrinkTranscriptParagraph(0, listOf(
            BrinkTranscriptPhrase(0, 725L, "Spoken words"),
            BrinkTranscriptPhrase(1, null, "untimed words"),
        ))
        var sought: Long? = null
        val rendered = brinkTranscriptText(paragraph, emptyList(), Color.Transparent) { sought = it }
        assertEquals("Spoken words untimed words", rendered.text)
        val link = rendered.getLinkAnnotations(0, rendered.length).single().item as LinkAnnotation.Clickable
        assertEquals(TextDecoration.None, link.styles?.style?.textDecoration)
        assertEquals(Color.Unspecified, link.styles?.style?.color)
        assertTrue(rendered.spanStyles.none { it.item.fontWeight != null })
        link.linkInteractionListener?.onClick(link)
        assertEquals(725L, sought)
        val untimed = brinkTranscriptText(paragraph.copy(phrases = listOf(paragraph.phrases.last())), emptyList(),
            Color.Transparent) { error("Untimed text must never seek") }
        assertEquals("untimed words", untimed.text)
        assertTrue(untimed.getLinkAnnotations(0, untimed.length).isEmpty())
    }

    @Test fun wholeLineStaysBrightAcrossWordsAndBreaksPreserveSeekOffsets() {
        val words = "First second third fourth fifth sixth. Next line.".split(' ')
        val document = BrinkTranscriptPresentation.build(words.mapIndexed { i, word ->
            TranscriptCue(i * 400L, i * 400L + 300, word)
        })
        val paragraph = document.paragraphs.single()
        val lines = document.lines
        var sought = -1L
        val text = brinkTranscriptText(paragraph, emptyList(), Color.Transparent, lines) { sought = it }
        assertEquals("First second third fourth fifth sixth.\nNext line.", text.text)
        assertTrue(text.spanStyles.none { it.item.fontWeight != null || it.item.background != Color.Unspecified })
        for (time in listOf(0L, 420L, 1800L, 2399L, 2400L)) {
            val active = lines.range(lines.activeAt(time))
            assertEquals(if (time < 2400) "First second third fourth fifth sixth." else "Next line.",
                text.text.substring(active))
        }
        val link = text.getLinkAnnotations(0, text.length)[6].item as LinkAnnotation.Clickable
        link.linkInteractionListener?.onClick(link)
        assertEquals(2400L, sought)
    }

    @Test fun mutedReadingToneUsesReducedOpacityOnDarkAndLightSurfaces() {
        listOf(Color(0xFF141414) to Color.White, Color(0xFFF6F6F6) to Color.Black).forEach { (background, expected) ->
            val (muted, current) = brinkTranscriptForegrounds(background)
            assertEquals(expected, current)
            assertNotEquals(muted, current)
            assertEquals(.20f, muted.alpha, .005f)
            val (medium, _) = brinkTranscriptForegrounds(background, BrinkContrastLevel.Medium)
            assertTrue(BrinkArtworkTones.contrast(background, medium.compositeOver(background)) >= 7f)
            assertEquals(expected to expected, brinkTranscriptForegrounds(background, BrinkContrastLevel.High))
        }
    }
}
