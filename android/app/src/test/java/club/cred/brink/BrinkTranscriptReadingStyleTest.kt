package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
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
        val rendered = brinkTranscriptText(paragraph, emptyList(), Color.Transparent, activeRange = 0..5, activeColor = Color.White, activeBackground = Color.Black) { sought = it }
        assertEquals("Spoken words untimed words", rendered.text)
        val link = rendered.getLinkAnnotations(0, rendered.length).single().item as LinkAnnotation.Clickable
        assertEquals(TextDecoration.None, link.styles?.style?.textDecoration)
        assertEquals(Color.Unspecified, link.styles?.style?.color)
        val highlight = rendered.spanStyles.single { it.start == 0 && it.end == 6 }
        assertEquals(SpanStyle(color = Color.White, background = Color.Black), highlight.item)
        link.linkInteractionListener?.onClick(link)
        assertEquals(725L, sought)
        val untimed = brinkTranscriptText(paragraph.copy(phrases = listOf(paragraph.phrases.last())), emptyList(),
            Color.Transparent) { error("Untimed text must never seek") }
        assertEquals("untimed words", untimed.text)
        assertTrue(untimed.getLinkAnnotations(0, untimed.length).isEmpty())
    }

    @Test fun currentWordRangeAdvancesWithoutLightingEarlierWords() {
        val document = BrinkTranscriptPresentation.build(listOf(
            TranscriptCue(100L, 400L, "First"), TranscriptCue(420L, 740L, "second"), TranscriptCue(760L, 1000L, "third."),
        ))
        val line = document.lines.activeAt(200L)
        val text = document.paragraphs.single().phrases.joinToString(" ") { it.text }
        assertEquals("First", text.substring(checkNotNull(document.lines.spokenRange(line, 200L))))
        assertEquals("second", text.substring(checkNotNull(document.lines.spokenRange(line, 520L))))
        assertEquals("third.", text.substring(checkNotNull(document.lines.spokenRange(line, 820L))))
    }

    @Test fun mutedReadingToneUsesReducedOpacityOnDarkAndLightSurfaces() {
        listOf(Color(0xFF141414) to Color.White, Color(0xFFF6F6F6) to Color.Black).forEach { (background, expected) ->
            val (muted, current) = brinkTranscriptForegrounds(background)
            assertEquals(expected, current)
            assertNotEquals(muted, current)
            assertTrue(BrinkArtworkTones.contrast(background, muted.compositeOver(background)) >= 4.5f)
            val (medium, _) = brinkTranscriptForegrounds(background, BrinkContrastLevel.Medium)
            assertTrue(BrinkArtworkTones.contrast(background, medium.compositeOver(background)) >= 7f)
            assertEquals(expected to expected, brinkTranscriptForegrounds(background, BrinkContrastLevel.High))
        }
    }
}
