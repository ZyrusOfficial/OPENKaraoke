package com.openkaraoke.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class StageGeometryTest {

    private val tolerance = 0.5f

    @Test
    fun `wider than 16 by 9 letterboxes left and right`() {
        // A typical landscape phone: 2400 x 1080 = 2.22:1
        val (w, h) = StageGeometry.letterbox(2400f, 1080f)
        assertEquals(1080f * 16f / 9f, w, tolerance)
        assertEquals(1080f, h, tolerance)
        assertEquals(0f, StageGeometry.verticalBarDp(2400f, 1080f), tolerance)
        assertEquals(2400f - w, StageGeometry.horizontalBarDp(2400f, 1080f), tolerance)
    }

    @Test
    fun `taller than 16 by 9 letterboxes top and bottom`() {
        // A portrait phone showing the stage: 1080 x 2400
        val (w, h) = StageGeometry.letterbox(1080f, 2400f)
        assertEquals(1080f, w, tolerance)
        assertEquals(1080f * 9f / 16f, h, tolerance)
        assertEquals(0f, StageGeometry.horizontalBarDp(1080f, 2400f), tolerance)
        assertEquals(2400f - h, StageGeometry.verticalBarDp(1080f, 2400f), tolerance)
    }

    @Test
    fun `exact 16 by 9 has no bars`() {
        val (w, h) = StageGeometry.letterbox(1920f, 1080f)
        assertEquals(1920f, w, tolerance)
        assertEquals(1080f, h, tolerance)
        assertEquals(0, StageGeometry.barPercent(1920f, 1080f))
    }

    @Test
    fun `bar percentage for a 19_5 by 9 phone`() {
        // 2340 x 1080 = 2.166:1. A 16:9 box 1080 tall is 1920 wide, so the *width* is what
        // is left over: there are no vertical bars at all for a wide screen. The old
        // expectation of 7% was simply wrong and had been failing unnoticed, because the
        // workflow ran tests with continue-on-error.
        assertEquals(0, StageGeometry.barPercent(2340f, 1080f))
        val (w, h) = StageGeometry.letterbox(2340f, 1080f)
        assertEquals(1080f, h, tolerance)
        assertEquals(420f, StageGeometry.horizontalBarDp(2340f, 1080f), tolerance)
        assertEquals(1080f * 16f / 9f, w, tolerance)
    }

    @Test
    fun `a tall phone letterboxes top and bottom`() {
        // Portrait-ish 1080 x 2400: the 16:9 box is limited by width.
        val (w, h) = StageGeometry.letterbox(1080f, 2400f)
        assertEquals(1080f, w, tolerance)
        assertEquals(607.5f, h, tolerance)
        assertEquals(2400f - h, StageGeometry.verticalBarDp(1080f, 2400f), tolerance)
    }

    @Test
    fun `degenerate sizes are safe`() {
        assertEquals(0f, StageGeometry.letterbox(0f, 1080f).first)
        assertEquals(0f, StageGeometry.letterbox(1920f, 0f).second)
        assertEquals(0, StageGeometry.barPercent(0f, 0f))
    }

    @Test
    fun `letterboxed box always fits inside the container`() {
        val sizes = listOf(
            1080f to 2400f,
            2400f to 1080f,
            1920f to 1080f,
            1440f to 3120f,
            800f to 1280f
        )
        for ((w, h) in sizes) {
            val (bw, bh) = StageGeometry.letterbox(w, h)
            assertEquals(true, bw <= w + tolerance)
            assertEquals(true, bh <= h + tolerance)
            assertEquals(StageGeometry.TARGET_ASPECT, bw / bh, 0.001f)
        }
    }

    @Test
    fun `mirror squish width is derived from the screen height only`() {
        // The TV always ends up 16:9, so the stage width has to be height * 16/9
        // regardless of how wide the phone panel actually is.
        assertEquals(1920, mirrorStageWidthPx(1080))
        assertEquals(2160, mirrorStageWidthPx(1215))
    }

    @Test
    fun `mirror squish on a 2340x1080 panel squashes by the phone aspect`() {
        val screenW = 2340f
        val screenH = 1080f
        val stageW = mirrorStageWidthPx(1080).toFloat()
        // Drawing the stage across the full panel stretches it by this factor...
        val stretch = screenW / stageW
        // ...and the TV's stretch back to 16:9 is exactly (screenW / screenH) / (16/9).
        val tvStretch = (screenW / screenH) / StageGeometry.TARGET_ASPECT
        assertEquals(tvStretch, stretch, 0.001f)
        // Net effect: 16:9 video, no letterbox bars, full panel used.
        assertEquals(16f / 9f, (stageW / screenH), 0.001f)
    }
}
