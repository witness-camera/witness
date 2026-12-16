package com.witnessrecord.app.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveGeometryTest {
    @Test fun portraitPhoneGivesPortraitLivePicture() {
        // 1920x1080 sensor frame turned 90 degrees stands up as 1080x1920 -> 720x1280.
        assertEquals(LiveGeometry.Size(720, 1280), LiveGeometry.liveSize(1920, 1080, 90))
        assertEquals(LiveGeometry.Size(720, 1280), LiveGeometry.liveSize(1920, 1080, 270))
    }

    @Test fun landscapeStaysLandscape() {
        assertEquals(LiveGeometry.Size(1280, 720), LiveGeometry.liveSize(1920, 1080, 0))
        assertEquals(LiveGeometry.Size(1280, 720), LiveGeometry.liveSize(1920, 1080, 180))
    }

    @Test fun neverUpscalesAndAlwaysEven() {
        assertEquals(LiveGeometry.Size(640, 480), LiveGeometry.liveSize(640, 480, 0))
        for ((w, h) in listOf(4032 to 3024, 3840 to 2160, 1920 to 1440, 1600 to 1200, 1441 to 1081)) {
            for (r in listOf(0, 90, 180, 270)) {
                val size = LiveGeometry.liveSize(w, h, r)
                assertTrue("$w x $h at $r -> $size", size.width % 2 == 0 && size.height % 2 == 0)
                assertTrue(minOf(size.width, size.height) <= 720)
            }
        }
    }

    @Test fun fourByThreeKeepsItsShape() {
        // 4000x3000 upright landscape: 960x720.
        assertEquals(LiveGeometry.Size(960, 720), LiveGeometry.liveSize(4000, 3000, 0))
    }

    @Test fun stripIsScaledAsIs() {
        assertEquals(LiveGeometry.Size(1280, 720), LiveGeometry.liveSizeForStrip(1920, 1080))
        assertEquals(LiveGeometry.Size(1280, 720), LiveGeometry.liveSizeForStrip(1280, 720))
    }

    @Test fun uprightQuadMapsCornersLikeTheStripQuad() {
        // Whole frame at 0 degrees is the plain full-screen quad.
        assertArrayEquals(
            floatArrayOf(-1f, 1f, 0f, 0f, -1f, -1f, 0f, 1f, 1f, 1f, 1f, 0f, 1f, -1f, 1f, 1f),
            LiveGeometry.uprightQuad(0), 0f,
        )
        // 90 degrees: the upright top-left (0,0) comes from camera (0, 1).
        val q = LiveGeometry.uprightQuad(90)
        assertEquals(0f, q[2], 0f); assertEquals(1f, q[3], 0f)
        // 180: top-left comes from (1,1).
        val q180 = LiveGeometry.uprightQuad(180)
        assertEquals(1f, q180[2], 0f); assertEquals(1f, q180[3], 0f)
        // 270: top-left comes from (1, 0).
        val q270 = LiveGeometry.uprightQuad(270)
        assertEquals(1f, q270[2], 0f); assertEquals(0f, q270[3], 0f)
    }

    @Test fun stripQuadStillCropsTheMiddle() {
        val q = CameraOverlayRenderer.stripQuad(0, 1920, 1080)
        // Full width of a 16:9 frame: no crop.
        assertEquals(0f, q[3], 0.0001f)
        val tall = CameraOverlayRenderer.stripQuad(0, 1080, 1920)
        // 1080 wide x 607.5 tall strip from 1920: top at ~0.342.
        assertEquals((1f - 1080f * 9 / 16 / 1920) / 2, tall[3], 0.0001f)
    }
}
