package com.witnessrecord.app.capture

/**
 * The picture sizes and frame mapping for the live stream.
 *
 * The recording keeps the camera's own sensor-oriented frame and tells the
 * container to rotate it at playback. A live segment has no such hint, so the
 * live picture is drawn upright and the size here is the *upright* size.
 */
object LiveGeometry {
    /** The short side of the live picture: 720p. */
    const val TARGET_SHORT_SIDE = 720

    /** Frames per second the live encoder is fed, at most. A 60 fps camera has every other frame skipped. */
    const val MAX_FPS = 30

    data class Size(val width: Int, val height: Int)

    /**
     * The live picture for a camera frame of [cameraWidth] x [cameraHeight] that has to
     * turn by [rotationDegrees] to stand upright. Never larger than the camera
     * gives, short side at most 720, both sides even (H.264 needs it).
     */
    fun liveSize(cameraWidth: Int, cameraHeight: Int, rotationDegrees: Int): Size {
        val turned = rotationDegrees % 180 != 0
        return fit(if (turned) cameraHeight else cameraWidth, if (turned) cameraWidth else cameraHeight)
    }

    /** The live picture for the stealth landscape strip, which is already upright. */
    fun liveSizeForStrip(stripWidth: Int, stripHeight: Int): Size = fit(stripWidth, stripHeight)

    private fun fit(uprightWidth: Int, uprightHeight: Int): Size {
        val shortSide = minOf(uprightWidth, uprightHeight)
        val scale = if (shortSide > TARGET_SHORT_SIDE) TARGET_SHORT_SIDE.toDouble() / shortSide else 1.0
        fun even(value: Double) = maxOf(2, (Math.round(value) / 2 * 2).toInt())
        return Size(even(uprightWidth * scale), even(uprightHeight * scale))
    }

    /**
     * A full-screen quad whose texture coordinates stand the camera frame upright:
     * an upright point (x, y) comes from the camera frame's (u, v) as
     * 0 degrees (x, y); 90 (y, 1-x); 180 (1-x, 1-y); 270 (1-y, x). Rows run
     * from [top] to [bottom] of the upright frame (0 to 1 for the whole of it).
     * Vertex order: top-left, bottom-left, top-right, bottom-right; each is x, y, u, v.
     */
    fun uprightQuad(rotationDegrees: Int, top: Float = 0f, bottom: Float = 1f): FloatArray {
        fun source(x: Float, y: Float): Pair<Float, Float> = when ((rotationDegrees % 360 + 360) % 360) {
            90 -> y to 1f - x
            180 -> 1f - x to 1f - y
            270 -> 1f - y to x
            else -> x to y
        }
        val topLeft = source(0f, top)
        val bottomLeft = source(0f, bottom)
        val topRight = source(1f, top)
        val bottomRight = source(1f, bottom)
        return floatArrayOf(
            -1f, 1f, topLeft.first, topLeft.second,
            -1f, -1f, bottomLeft.first, bottomLeft.second,
            1f, 1f, topRight.first, topRight.second,
            1f, -1f, bottomRight.first, bottomRight.second,
        )
    }
}
