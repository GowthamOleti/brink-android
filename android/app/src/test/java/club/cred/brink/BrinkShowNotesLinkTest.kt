package club.cred.brink

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import club.cred.brink.thirdparty.PocketCastsShowNotes
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class BrinkShowNotesLinkTest {
    @Test fun bareWebUrlsJoinPublisherLinksAndSeekTimestamps() {
        val clicked = mutableListOf<String>()
        val rendered = brinkShowNotesText(
            """<p>At 01:02 see https://example.com/plain?item=3&amp;mode=all, then <a href="https://example.org/target">https://example.com/label</a>.</p>""",
            LinkInteractionListener { clicked += (it as LinkAnnotation.Url).url },
        )
        val spans = rendered.getLinkAnnotations(0, rendered.length).sortedBy { it.start }
        assertEquals(listOf("01:02", "https://example.com/plain?item=3&mode=all", "https://example.com/label"),
            spans.map { rendered.text.substring(it.start, it.end) })
        spans.forEach { span -> (span.item as LinkAnnotation.Url).linkInteractionListener?.onClick(span.item) }
        assertEquals(62_000L, PocketCastsShowNotes.seekPosition(clicked[0]))
        assertEquals(listOf("https://example.com/plain?item=3&mode=all", "https://example.org/target"), clicked.drop(1))
    }
}
