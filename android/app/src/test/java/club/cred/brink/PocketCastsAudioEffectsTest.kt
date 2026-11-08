package club.cred.brink

import club.cred.brink.thirdparty.PocketCastsAudioEffects
import org.junit.Assert.*
import org.junit.Test

class PocketCastsAudioEffectsTest {
    private class Effect(private val failEnable: Boolean = false) : PocketCastsAudioEffects.Effect {
        var enabledValue = false
        var released = false
        override fun setEnabled(enabled: Boolean) { if (failEnable) error("unsupported"); this.enabledValue = enabled }
        override fun release() { released = true }
    }
    private class Backend : PocketCastsAudioEffects.Backend {
        var failEnhancer = false
        var enhancer = Effect()
        val equalizer = Effect()
        var fallbackCalls = 0
        override fun enhancer(sessionId: Int): PocketCastsAudioEffects.Effect {
            if (failEnhancer) error("unsupported")
            return enhancer
        }
        override fun equalizer(sessionId: Int): PocketCastsAudioEffects.Effect { fallbackCalls++; return equalizer }
    }
    @Test fun nativeBoostUsesUpstreamGainAndRespectsTheSavedToggle() {
        val backend = Backend()
        val effects = PocketCastsAudioEffects(backend)
        effects.setEnabled(true)
        effects.attach(42)
        assertEquals(1000, PocketCastsAudioEffects.TARGET_GAIN_MB)
        assertTrue(backend.enhancer.enabledValue)
        assertEquals(0, backend.fallbackCalls)
        effects.setEnabled(false)
        assertFalse(backend.enhancer.enabledValue)
    }
    @Test fun unsupportedEnhancerUsesEqualizerAndClampsHardwareBands() {
        val backend = Backend().apply { failEnhancer = true }
        val effects = PocketCastsAudioEffects(backend)
        effects.setEnabled(true); effects.attach(42)
        assertTrue(backend.equalizer.enabledValue)
        assertEquals(1, backend.fallbackCalls)
        assertEquals(600.toShort(), PocketCastsAudioEffects.bandGain(1500, -600, 600))
        assertEquals((-300).toShort(), PocketCastsAudioEffects.bandGain(60, -300, 300))
        assertEquals(0.toShort(), PocketCastsAudioEffects.bandGain(12000, -600, 600))
    }
    @Test fun failedEnableReleasesCandidateBeforeFallback() {
        val backend = Backend().apply { enhancer = Effect(failEnable = true) }
        val effects = PocketCastsAudioEffects(backend)
        effects.attach(42)
        assertTrue(backend.enhancer.released)
        assertEquals(1, backend.fallbackCalls)
    }
    @Test fun replacingOrDisposingSessionReleasesNativeResources() {
        val backend = Backend()
        val effects = PocketCastsAudioEffects(backend)
        effects.attach(42)
        val first = backend.enhancer
        backend.enhancer = Effect()
        effects.attach(43)
        assertTrue(first.released)
        assertFalse(backend.enhancer.released)
        effects.release()
        assertTrue(backend.enhancer.released)
    }
}
