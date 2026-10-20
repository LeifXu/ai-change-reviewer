package dev.local.aichangereviewer.editor

import java.awt.Color
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Timing and easing for review chrome.
 *
 * The functions are pure so tests can drive them without a Swing timer.
 * [allows] is the reduce-motion gate: the plugin setting, unit-test mode,
 * the simplified UI, and the IDE showing-animation duration.
 */
internal object Motion {
    const val ENTER_MS: Int = 180
    const val HOVER_MS: Int = 160
    const val FLASH_MS: Int = 140
    const val EXIT_MS: Int = 180
    const val COLLAPSE_MS: Int = 200
    const val PULSE_MS: Int = 420
    const val FRAME_MS: Int = 16

    fun easeOutCubic(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        val remaining = 1f - clamped
        return 1f - remaining * remaining * remaining
    }

    fun easeInCubic(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        return clamped * clamped * clamped
    }

    /**
     * Ease-out with a small overshoot that settles at 1.
     * Used for progress so the bar arrives instead of stopping dead.
     */
    fun spring(t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        val overshoot = 1.06f
        val raw = overshoot * easeOutCubic(clamped)
        if (clamped >= 0.82f) {
            return Motion.mix(raw, 1f, (clamped - 0.82f) / 0.18f)
        }
        return raw.coerceAtMost(overshoot)
    }

    fun unit(elapsedMs: Long, durationMs: Int): Float {
        if (durationMs <= 0) {
            return 1f
        }
        if (elapsedMs <= 0L) {
            return 0f
        }
        return (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    fun eased(elapsedMs: Long, durationMs: Int): Float = easeOutCubic(unit(elapsedMs, durationMs))

    fun mix(from: Float, to: Float, t: Float): Float {
        val amount = t.coerceIn(0f, 1f)
        return from + (to - from) * amount
    }

    fun mix(from: Color, to: Color, t: Float): Color {
        val amount = t.coerceIn(0f, 1f)
        if (amount <= 0f) {
            return from
        }
        if (amount >= 1f) {
            return to
        }
        fun channel(start: Int, end: Int): Int = (start + (end - start) * amount).roundToInt().coerceIn(0, 255)
        return Color(
            channel(from.red, to.red),
            channel(from.green, to.green),
            channel(from.blue, to.blue),
            channel(from.alpha, to.alpha),
        )
    }

    /**
     * Returns [color] itself when it is already fully opaque and [alpha] is 1,
     * so a settled highlight keeps the scheme color's exact RGB.
     */
    fun withAlpha(color: Color, alpha: Float): Color {
        val channel = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        if (channel == 255 && color.alpha == 255) {
            return color
        }
        return Color(color.red, color.green, color.blue, channel)
    }

    fun allows(
        animationsEnabled: Boolean,
        unitTestMode: Boolean,
        simplifiedUi: Boolean,
        showingDurationMs: Int,
    ): Boolean {
        return animationsEnabled && !unitTestMode && !simplifiedUi && showingDurationMs > 0
    }
}

/**
 * Hover amount for one control cluster.
 *
 * Each control eases from its previous amount to 0 or 1 over [Motion.HOVER_MS].
 * Press is immediate so a click reads before the editor removes the inlay.
 */
internal class HoverMixer {
    private val from = HashMap<HunkControl, Float>()
    private val target = HashMap<HunkControl, Float>()
    private val startedAt = HashMap<HunkControl, Long>()
    private var pressed: HunkControl? = null

    fun setHover(control: HunkControl?, now: Long): Boolean {
        var changed = false
        for (candidate in HunkControl.entries) {
            val next = if (candidate == control) 1f else 0f
            val currentTarget = target[candidate] ?: 0f
            if (currentTarget != next) {
                from[candidate] = amount(candidate, now)
                target[candidate] = next
                startedAt[candidate] = now
                changed = true
            }
        }
        return changed
    }

    fun press(control: HunkControl?) {
        pressed = control
    }

    fun isPressed(control: HunkControl): Boolean = pressed == control

    fun amount(control: HunkControl, now: Long): Float {
        val start = from[control] ?: 0f
        val end = target[control] ?: 0f
        val origin = startedAt[control] ?: now
        return Motion.mix(start, end, Motion.eased(now - origin, Motion.HOVER_MS))
    }

    fun moving(now: Long): Boolean {
        return HunkControl.entries.any { control ->
            val end = target[control] ?: 0f
            abs(amount(control, now) - end) > 0.001f
        }
    }
}

/**
 * Fade, flash, collapse, and pulse for one hunk marker.
 *
 * Enter eases opacity and height to 1. [leave] with `collapse` shrinks height
 * while fading. Without collapse, a short flash is followed by a fade, which
 * is the accept transition. [pulse] brightens a marker that stays on screen.
 */
internal class HighlightMotion {
    private var enterAt: Long = 0L
    private var leaveAt: Long? = null
    private var collapse: Boolean = false
    private var pulseAt: Long? = null

    val leaving: Boolean
        get() = leaveAt != null

    fun start(now: Long) {
        enterAt = now
        leaveAt = null
        collapse = false
        pulseAt = null
    }

    fun leave(now: Long, collapse: Boolean) {
        if (leaveAt != null) {
            return
        }
        leaveAt = now
        this.collapse = collapse
    }

    fun pulse(now: Long) {
        if (leaveAt != null) {
            return
        }
        pulseAt = now
    }

    fun opacity(now: Long): Float {
        val leave = leaveAt
        if (leave != null && now >= leave) {
            val elapsed = now - leave
            if (collapse) {
                return 1f - Motion.eased(elapsed, Motion.COLLAPSE_MS)
            }
            if (elapsed < Motion.FLASH_MS) {
                return 1f
            }
            return 1f - Motion.eased(elapsed - Motion.FLASH_MS, Motion.EXIT_MS)
        }
        return Motion.eased(now - enterAt, Motion.ENTER_MS)
    }

    fun height(now: Long): Float {
        val leave = leaveAt
        if (leave != null && collapse && now >= leave) {
            return 1f - Motion.eased(now - leave, Motion.COLLAPSE_MS)
        }
        // Appearance fades opacity. Height stays full until a collapse so the
        // editor does not reflow on every entering frame.
        return 1f
    }

    fun flash(now: Long): Float {
        pulseAt?.let { start ->
            val elapsed = now - start
            if (elapsed in 0..Motion.PULSE_MS.toLong()) {
                return bump(elapsed, Motion.PULSE_MS)
            }
        }
        val leave = leaveAt ?: return 0f
        if (collapse || now < leave) {
            return 0f
        }
        val elapsed = now - leave
        if (elapsed > Motion.FLASH_MS) {
            return 0f
        }
        return bump(elapsed, Motion.FLASH_MS)
    }

    fun finished(now: Long): Boolean {
        val leave = leaveAt ?: return false
        val total = if (collapse) Motion.COLLAPSE_MS else Motion.FLASH_MS + Motion.EXIT_MS
        return now - leave >= total
    }

    fun moving(now: Long): Boolean {
        if (!finished(now) && leaveAt != null) {
            return true
        }
        if (leaveAt == null && opacity(now) < 0.999f) {
            return true
        }
        val pulse = pulseAt
        if (pulse != null && now - pulse in 0..Motion.PULSE_MS.toLong()) {
            return true
        }
        return false
    }

    private fun bump(elapsedMs: Long, durationMs: Int): Float {
        val t = Motion.unit(elapsedMs, durationMs)
        val up = if (t < 0.5f) t / 0.5f else (1f - t) / 0.5f
        return up.coerceIn(0f, 1f)
    }
}

/** Parses `Review 2/5` style labels into a 0..1 bar fraction. */
internal object BannerMath {
    private val fractionPattern = Regex("""(\d+)\s*(?:/|of)\s*(\d+)""")

    fun fraction(progress: String): Float {
        val match = fractionPattern.find(progress) ?: return 0f
        val index = match.groupValues[1].toIntOrNull() ?: return 0f
        val total = match.groupValues[2].toIntOrNull() ?: return 0f
        if (total <= 0) {
            return 0f
        }
        return (index.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    }
}
