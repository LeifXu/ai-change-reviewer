package dev.local.aichangereviewer

import dev.local.aichangereviewer.editor.BannerMath
import dev.local.aichangereviewer.editor.HighlightMotion
import dev.local.aichangereviewer.editor.HoverMixer
import dev.local.aichangereviewer.editor.HunkControl
import dev.local.aichangereviewer.editor.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color

class MotionTest {
    @Test
    fun easeOutCubicIsMonotonicAndReachesBothEnds() {
        assertEquals(0f, Motion.easeOutCubic(0f), 0.0001f)
        assertEquals(1f, Motion.easeOutCubic(1f), 0.0001f)
        var previous = -1f
        var step = 0f
        while (step <= 1f) {
            val value = Motion.easeOutCubic(step)
            assertTrue(value >= previous)
            previous = value
            step += 0.1f
        }
        assertTrue(Motion.easeOutCubic(0.5f) > 0.5f)
    }

    @Test
    fun allowsRequiresSettingAndIdeMotion() {
        assertTrue(Motion.allows(animationsEnabled = true, unitTestMode = false, simplifiedUi = false, showingDurationMs = 130))
        assertFalse(Motion.allows(animationsEnabled = false, unitTestMode = false, simplifiedUi = false, showingDurationMs = 130))
        assertFalse(Motion.allows(animationsEnabled = true, unitTestMode = true, simplifiedUi = false, showingDurationMs = 130))
        assertFalse(Motion.allows(animationsEnabled = true, unitTestMode = false, simplifiedUi = true, showingDurationMs = 130))
        assertFalse(Motion.allows(animationsEnabled = true, unitTestMode = false, simplifiedUi = false, showingDurationMs = 0))
        assertFalse(Motion.allows(animationsEnabled = true, unitTestMode = false, simplifiedUi = false, showingDurationMs = -1))
    }

    @Test
    fun withAlphaKeepsOpaqueColor() {
        val color = Color(10, 20, 30, 255)
        assertTrue(Motion.withAlpha(color, 1f) === color)
        val faded = Motion.withAlpha(color, 0.5f)
        assertEquals(128, faded.alpha)
        assertEquals(10, faded.red)
    }

    @Test
    fun hoverReachesTargetWithinDuration() {
        val hover = HoverMixer()
        assertTrue(hover.setHover(HunkControl.ACCEPT, now = 0L))
        assertEquals(0f, hover.amount(HunkControl.ACCEPT, 0L), 0.001f)
        assertTrue(hover.amount(HunkControl.ACCEPT, 80L) > 0.4f)
        assertEquals(1f, hover.amount(HunkControl.ACCEPT, Motion.HOVER_MS.toLong()), 0.001f)
        assertEquals(0f, hover.amount(HunkControl.REJECT, Motion.HOVER_MS.toLong()), 0.001f)
        assertFalse(hover.moving(Motion.HOVER_MS.toLong()))
        assertFalse(hover.setHover(HunkControl.ACCEPT, now = 200L))
        assertTrue(hover.setHover(null, now = 200L))
        assertEquals(0f, hover.amount(HunkControl.ACCEPT, 200L + Motion.HOVER_MS), 0.001f)
        hover.press(HunkControl.REJECT)
        assertTrue(hover.isPressed(HunkControl.REJECT))
        assertFalse(hover.isPressed(HunkControl.ACCEPT))
    }

    @Test
    fun highlightFadesInThenFlashesAndFadesOut() {
        val motion = HighlightMotion()
        motion.start(0L)
        assertEquals(0f, motion.opacity(0L), 0.001f)
        assertEquals(1f, motion.height(0L), 0.001f)
        assertTrue(motion.opacity(90L) in 0.4f..0.99f)
        assertEquals(1f, motion.opacity(Motion.ENTER_MS.toLong()), 0.001f)
        assertTrue(motion.moving(90L))
        assertFalse(motion.finished(Motion.ENTER_MS.toLong()))

        motion.leave(200L, collapse = false)
        assertEquals(1f, motion.opacity(200L), 0.001f)
        assertTrue(motion.flash(200L + Motion.FLASH_MS / 2) > 0.8f)
        val done = 200L + Motion.FLASH_MS + Motion.EXIT_MS
        assertEquals(0f, motion.opacity(done), 0.001f)
        assertTrue(motion.finished(done))
        assertFalse(motion.moving(done))
    }

    @Test
    fun collapseShrinksHeightAndFades() {
        val motion = HighlightMotion()
        motion.start(0L)
        motion.leave(50L, collapse = true)
        assertEquals(1f, motion.height(50L), 0.001f)
        assertTrue(motion.height(50L + Motion.COLLAPSE_MS / 2) < 0.7f)
        assertEquals(0f, motion.height(50L + Motion.COLLAPSE_MS), 0.001f)
        assertEquals(0f, motion.opacity(50L + Motion.COLLAPSE_MS), 0.001f)
        assertEquals(0f, motion.flash(50L + 20L), 0.001f)
        assertTrue(motion.finished(50L + Motion.COLLAPSE_MS))
        motion.leave(80L, collapse = false)
        assertTrue(motion.finished(50L + Motion.COLLAPSE_MS))
    }

    @Test
    fun pulseBrightensWithoutLeaving() {
        val motion = HighlightMotion()
        motion.start(0L)
        motion.pulse(Motion.ENTER_MS.toLong())
        val mid = Motion.ENTER_MS + Motion.PULSE_MS / 2
        assertTrue(motion.flash(mid.toLong()) > 0.8f)
        assertEquals(1f, motion.opacity(mid.toLong()), 0.001f)
        assertFalse(motion.finished(mid.toLong()))
        assertFalse(motion.moving((Motion.ENTER_MS + Motion.PULSE_MS + 1).toLong()))
    }

    @Test
    fun bannerFractionReadsReviewProgress() {
        assertEquals(0.4f, BannerMath.fraction("Review 2/5"), 0.001f)
        assertEquals(0.4f, BannerMath.fraction("2 of 5"), 0.001f)
        assertEquals(1f, BannerMath.fraction("1/1"), 0.001f)
        assertEquals(0f, BannerMath.fraction("Review"), 0.001f)
        assertEquals(0f, BannerMath.fraction("0/0"), 0.001f)
    }
}
