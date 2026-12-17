package ru.ivanivorontsov.tropa.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPolicyTest {

    // --- leave mode storage ---

    @Test
    fun leaveModeDefaultsToMiniature() {
        assertEquals(LeaveMode.PIP, LeaveMode.DEFAULT)
        assertEquals(LeaveMode.PIP, LeaveMode.from(null))
        assertEquals(LeaveMode.PIP, LeaveMode.from("garbage"))
    }

    @Test
    fun leaveModeRoundTripsThroughItsId() {
        LeaveMode.entries.forEach { assertEquals(it, LeaveMode.from(it.id)) }
    }

    // --- picture-in-picture (miniature) ---

    @Test
    fun autoPipOnlyForPlayingVideoInMiniatureMode() {
        assertTrue(PlaybackPolicy.shouldAutoEnterPip(LeaveMode.PIP, video = true, playing = true, pipSupported = true))
        assertFalse(PlaybackPolicy.shouldAutoEnterPip(LeaveMode.PIP, video = false, playing = true, pipSupported = true))
        assertFalse(PlaybackPolicy.shouldAutoEnterPip(LeaveMode.PIP, video = true, playing = false, pipSupported = true))
        assertFalse(PlaybackPolicy.shouldAutoEnterPip(LeaveMode.PIP, video = true, playing = true, pipSupported = false))
        assertFalse(PlaybackPolicy.shouldAutoEnterPip(LeaveMode.BACKGROUND, video = true, playing = true, pipSupported = true))
        assertFalse(PlaybackPolicy.shouldAutoEnterPip(LeaveMode.PAUSE, video = true, playing = true, pipSupported = true))
    }

    @Test
    fun homeButtonOpensMiniatureOnlyOnce() {
        assertEquals(LeaveAction.ENTER_PIP, PlaybackPolicy.onUserLeave(LeaveMode.PIP, true, true, true, inPip = false))
        assertEquals(LeaveAction.KEEP, PlaybackPolicy.onUserLeave(LeaveMode.PIP, true, true, true, inPip = true))
        assertEquals(LeaveAction.KEEP, PlaybackPolicy.onUserLeave(LeaveMode.BACKGROUND, true, true, true, inPip = false))
    }

    @Test
    fun visibleMiniatureKeepsVideo() {
        assertEquals(LeaveAction.KEEP, PlaybackPolicy.onStop(LeaveMode.PIP, video = true, inPip = true, screenOn = true))
    }

    @Test
    fun closingMiniatureStopsVideoButNotMusic() {
        assertEquals(LeaveAction.PAUSE, PlaybackPolicy.onPipClosed(video = true))
        assertEquals(LeaveAction.KEEP, PlaybackPolicy.onPipClosed(video = false))
    }

    // --- background ---

    @Test
    fun leavingAppKeepsSoundWithoutVideoDecoder() {
        assertEquals(LeaveAction.AUDIO_ONLY, PlaybackPolicy.onStop(LeaveMode.BACKGROUND, video = true, inPip = false, screenOn = true))
        // PiP refused by the system (or disabled by the user): sound still continues.
        assertEquals(LeaveAction.AUDIO_ONLY, PlaybackPolicy.onStop(LeaveMode.PIP, video = true, inPip = false, screenOn = true))
    }

    @Test
    fun pauseModeStopsVideoOnLeave() {
        assertEquals(LeaveAction.PAUSE, PlaybackPolicy.onStop(LeaveMode.PAUSE, video = true, inPip = false, screenOn = true))
    }

    @Test
    fun musicIsNeverTouchedOnStop() {
        LeaveMode.entries.forEach { mode ->
            listOf(true, false).forEach { screenOn ->
                listOf(true, false).forEach { inPip ->
                    assertEquals(LeaveAction.KEEP, PlaybackPolicy.onStop(mode, video = false, inPip = inPip, screenOn = screenOn))
                }
            }
        }
    }

    // --- screen lock ---

    @Test
    fun screenLockKeepsSoundInDefaultModes() {
        assertEquals(LeaveAction.AUDIO_ONLY, PlaybackPolicy.onStop(LeaveMode.PIP, video = true, inPip = false, screenOn = false))
        assertEquals(LeaveAction.AUDIO_ONLY, PlaybackPolicy.onStop(LeaveMode.BACKGROUND, video = true, inPip = false, screenOn = false))
    }

    @Test
    fun screenLockWhileInMiniatureReleasesDecoderButKeepsSound() {
        assertEquals(LeaveAction.AUDIO_ONLY, PlaybackPolicy.onStop(LeaveMode.PIP, video = true, inPip = true, screenOn = false))
    }

    @Test
    fun screenLockInPauseModePauses() {
        assertEquals(LeaveAction.PAUSE, PlaybackPolicy.onStop(LeaveMode.PAUSE, video = true, inPip = false, screenOn = false))
    }

    // --- PiP aspect ratio (IllegalArgumentException guard) ---

    @Test
    fun aspectOfNormalVideoIsKept() {
        val (w, h) = PlaybackPolicy.pipAspect(1920, 1080)
        assertEquals(1920f / 1080f, w.toFloat() / h, 0.001f)
        val (pw, ph) = PlaybackPolicy.pipAspect(1080, 1920)
        assertEquals(1080f / 1920f, pw.toFloat() / ph, 0.001f)
    }

    @Test
    fun unknownSizeGivesSixteenByNine() {
        assertEquals(16 to 9, PlaybackPolicy.pipAspect(0, 0))
        assertEquals(16 to 9, PlaybackPolicy.pipAspect(1920, 0))
        assertEquals(16 to 9, PlaybackPolicy.pipAspect(-1, 1080))
    }

    @Test
    fun extremeRatiosAreClampedToAndroidLimits() {
        assertEquals(239 to 100, PlaybackPolicy.pipAspect(4000, 100))
        assertEquals(100 to 239, PlaybackPolicy.pipAspect(100, 4000))
        listOf(1 to 1, 3840 to 1600, 720 to 1280, 1 to 10, 10 to 1).forEach { (w, h) ->
            val (aw, ah) = PlaybackPolicy.pipAspect(w, h)
            val ratio = aw.toFloat() / ah
            assertTrue("ratio $ratio for $w x $h", ratio <= 2.39f + 0.001f && ratio >= 1f / 2.39f - 0.001f)
            assertTrue(aw > 0 && ah > 0)
        }
    }

    @Test
    fun anamorphicPixelsAreApplied() {
        val (w, h) = PlaybackPolicy.pipAspect(720, 576, 1.4222f)
        assertEquals(720f * 1.4222f / 576f, w.toFloat() / h, 0.01f)
        assertEquals(PlaybackPolicy.pipAspect(1280, 720), PlaybackPolicy.pipAspect(1280, 720, Float.NaN))
        assertEquals(PlaybackPolicy.pipAspect(1280, 720), PlaybackPolicy.pipAspect(1280, 720, 0f))
    }

    // --- error recovery (no stuck or looping player) ---

    @Test
    fun brokenFileSkipsToNext() {
        assertEquals(3, PlaybackPolicy.nextAfterError(index = 2, count = 5, failedInRow = 1, repeatAll = false))
    }

    @Test
    fun brokenLastFileStopsUnlessRepeatAll() {
        assertNull(PlaybackPolicy.nextAfterError(index = 4, count = 5, failedInRow = 1, repeatAll = false))
        assertEquals(0, PlaybackPolicy.nextAfterError(index = 4, count = 5, failedInRow = 1, repeatAll = true))
    }

    @Test
    fun allFilesBrokenStopsInsteadOfLooping() {
        assertNull(PlaybackPolicy.nextAfterError(index = 1, count = 3, failedInRow = 3, repeatAll = true))
        assertNull(PlaybackPolicy.nextAfterError(index = 0, count = 1, failedInRow = 1, repeatAll = true))
        assertNull(PlaybackPolicy.nextAfterError(index = 0, count = 0, failedInRow = 1, repeatAll = true))
    }

    // --- artwork memory guard ---

    @Test
    fun hugeArtworkIsDownsampled() {
        assertEquals(1, PlaybackPolicy.sampleSize(500, 500))
        assertEquals(1, PlaybackPolicy.sampleSize(1024, 1024))
        assertEquals(2, PlaybackPolicy.sampleSize(3000, 3000))
        assertEquals(4, PlaybackPolicy.sampleSize(6000, 4000))
        assertEquals(1, PlaybackPolicy.sampleSize(-1, -1))
        val s = PlaybackPolicy.sampleSize(12000, 12000)
        assertTrue(12000 / s < 2048)
        assertEquals(0, Integer.bitCount(s) - 1)
    }
}
