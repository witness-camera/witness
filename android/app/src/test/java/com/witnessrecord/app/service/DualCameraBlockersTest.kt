package com.witnessrecord.app.service

import org.junit.Assert.assertEquals
import org.junit.Test

class DualCameraBlockersTest {
    private fun blockers(stealth: Boolean, isPro: Boolean = true, hdr: Boolean = false) = AppSettings.dualCameraBlockers(
        resolution = VideoResolution.HD1080, frameRate = VideoFrameRate.FPS30, codec = VideoCodec.H264,
        hdrRecording = hdr, stealthLandscape = stealth, isPro = isPro,
    )

    /** A Galaxy S25+ owner turned Stealth landscape on and the front camera quietly stopped, while Settings still showed it on. */
    @Test fun stealthLandscapeTurnsTheFrontCameraOffAndSaysSo() {
        assertEquals(listOf(AppSettings.DualCameraBlocker.STEALTH_LANDSCAPE), blockers(stealth = true))
    }

    @Test fun freeSettingsKeepBothCameras() {
        assertEquals(emptyList<AppSettings.DualCameraBlocker>(), blockers(stealth = false))
    }

    @Test fun withoutProStealthBlocksNothing() {
        assertEquals(emptyList<AppSettings.DualCameraBlocker>(), blockers(stealth = true, isPro = false))
    }
}
