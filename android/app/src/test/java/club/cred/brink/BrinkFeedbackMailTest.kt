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

    @Test fun threeFirmJoltsWithinASecondAreOneShake() {
        val shake = BrinkShakeGesture()
        val hard = 9.80665f * 3f
        assertFalse(shake.onSample(0, hard, 0f, 0f))
        assertFalse(shake.onSample(50, hard, 0f, 0f)) // same jolt
        assertFalse(shake.onSample(200, 0f, hard, 0f))
        assertTrue(shake.onSample(400, 0f, 0f, hard))
        // Cooldown: an immediate second shake does not ask again.
        listOf(600L, 800L, 1_000L).forEach { assertFalse(shake.onSample(it, hard, 0f, 0f)) }
        listOf(4_000L, 4_200L).forEach { assertFalse(shake.onSample(it, hard, 0f, 0f)) }
        assertTrue(shake.onSample(4_400, hard, 0f, 0f))
    }

    @Test fun aBriskShakeIsEnough() {
        val shake = BrinkShakeGesture()
        val brisk = 9.80665f * 2.2f
        assertFalse(shake.onSample(0, brisk, 0f, 0f))
        assertFalse(shake.onSample(160, -brisk, 0f, 0f))
        assertTrue(shake.onSample(320, brisk, 0f, 0f))
    }

    @Test fun walkingAndSlowJoltsAreNotShakes() {
        val shake = BrinkShakeGesture()
        val step = 9.80665f * 1.6f
        assertFalse((0L..3_000L step 150).any { shake.onSample(it, step, 0f, 0f) })
        val hard = 9.80665f * 3f
        assertFalse(shake.onSample(10_000, hard, 0f, 0f))
        assertFalse(shake.onSample(10_700, hard, 0f, 0f))
        assertFalse(shake.onSample(11_400, hard, 0f, 0f)) // window restarted at 11_400
    }
}
