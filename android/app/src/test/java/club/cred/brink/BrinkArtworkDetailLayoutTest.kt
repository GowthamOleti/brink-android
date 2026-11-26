package club.cred.brink

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BrinkArtworkDetailLayoutTest {
    @Test fun landscapePanesStackWhenTheIdentityColumnWouldBeTooNarrow() {
        assertNull(brinkArtworkDetailCoverWidth(480.dp, 320.dp, fontScale = 1f))
        assertNotNull(brinkArtworkDetailCoverWidth(560.dp, 320.dp, fontScale = 1f))
    }

    @Test fun enlargedTextStacksEvenWithRoomForSideBySideArtwork() {
        assertNotNull(brinkArtworkDetailCoverWidth(720.dp, 760.dp, fontScale = 1f))
        assertNull(brinkArtworkDetailCoverWidth(720.dp, 760.dp, fontScale = 1.4f))
    }
}
