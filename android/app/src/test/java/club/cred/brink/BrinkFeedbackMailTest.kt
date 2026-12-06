package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkFeedbackMailTest {
    @Test fun subjectNamesTheDeviceOnce() {
        assertEquals("Google Pixel 7", BrinkFeedbackMail.deviceName("Google", "Pixel 7"))
        assertEquals("Samsung SM-A155F", BrinkFeedbackMail.deviceName("samsung", "SM-A155F"))
        assertEquals("OnePlus Nord CE", BrinkFeedbackMail.deviceName("OnePlus", "OnePlus Nord CE"))
        assertEquals("Xiaomi", BrinkFeedbackMail.deviceName("Xiaomi", " "))
        assertEquals("Android device", BrinkFeedbackMail.deviceName("", ""))
        assertEquals("Brink feedback · Google Pixel 7", BrinkFeedbackMail.subject("Google Pixel 7"))
    }

    @Test fun bodyLeavesRoomAndCarriesTheBuild() {
        val body = BrinkFeedbackMail.body("1.0.4", 4, "release", "Google Pixel 7", "16", 36, "en-IN")
        assertTrue(body.startsWith("\n\n\n—\n"))
        assertTrue(body.contains("Build: Brink for Android 1.0.4 (4) · release"))
        assertTrue(body.contains("Device: Google Pixel 7 · Android 16 (API 36)"))
        assertTrue(body.contains("Language: en-IN"))
        assertEquals("feedback@trybrink.app", BrinkFeedbackMail.ADDRESS)
    }
}
