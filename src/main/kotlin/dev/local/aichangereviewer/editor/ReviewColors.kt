package dev.local.aichangereviewer.editor

import com.intellij.openapi.diff.DiffColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import dev.local.aichangereviewer.session.HunkKind
import java.awt.Color
import kotlin.math.max
import kotlin.math.min

/**
 * Colors for a pending hunk.
 *
 * Fills and the gutter stripe prefer the editor scheme:
 * [DiffColors.DIFF_INSERTED] (then [DiffColors.DIFF_MODIFIED]) for added lines,
 * and [DiffColors.DIFF_DELETED] for the deleted inlay. Bundled deleted colors
 * are gray, so a missing or neutral value falls back to a low-saturation red.
 * Deleted text stays the editor's normal foreground. A neon scheme color is
 * pulled toward the editor background so the line stays readable.
 */
internal object ReviewColors {
    val buttonBackground: Color = JBColor(Color(0xF6, 0xF8, 0xFA), Color(0x2D, 0x33, 0x3B))
    val buttonForeground: Color = JBColor(Color(0x1F, 0x23, 0x28), Color(0xE6, 0xED, 0xF3))
    val buttonBorder: Color = JBColor(Color(0xD0, 0xD7, 0xDE), Color(0x6E, 0x76, 0x81))

    val acceptFill: Color = JBColor(Color(0xE7, 0xF6, 0xEC), Color(0x1C, 0x33, 0x28))
    val acceptFillHover: Color = JBColor(Color(0xD7, 0xF0, 0xE0), Color(0x24, 0x40, 0x32))
    val acceptFillPressed: Color = JBColor(Color(0xC5, 0xE6, 0xD2), Color(0x16, 0x2C, 0x22))
    val acceptText: Color = JBColor(Color(0x1A, 0x7F, 0x37), Color(0x7D, 0xD3, 0xA0))
    val rejectFill: Color = JBColor(Color(0xF4, 0xF5, 0xF7), Color(0x2A, 0x2E, 0x34))
    val rejectFillHover: Color = JBColor(Color(0xF8, 0xE4, 0xE2), Color(0x4A, 0x2C, 0x2C))
    val rejectFillPressed: Color = JBColor(Color(0xF0, 0xD2, 0xCF), Color(0x3A, 0x24, 0x24))
    val rejectText: Color = JBColor(Color(0x3D, 0x44, 0x4D), Color(0xD0, 0xD7, 0xDE))
    val rejectTextHover: Color = JBColor(Color(0xA1, 0x3A, 0x32), Color(0xF0, 0xB4, 0xAE))
    val ghostFill: Color = JBColor(Color(0, 0, 0, 0), Color(0, 0, 0, 0))
    val ghostFillHover: Color = JBColor(Color(0xE8, 0xEA, 0xED), Color(0x33, 0x38, 0x3E))
    val segmentFill: Color = JBColor(Color(0, 0, 0, 14), Color(255, 255, 255, 18))
    val segmentFillHover: Color = JBColor(Color(0, 0, 0, 28), Color(255, 255, 255, 36))
    val ghostText: Color = JBColor(Color(0x57, 0x60, 0x6A), Color(0x9D, 0xA7, 0xB3))
    val pillBorder: Color = JBColor(Color(0, 0, 0, 28), Color(255, 255, 255, 36))
    val restoredBackground: Color = JBColor(Color(0xFF, 0xF4, 0xD8), Color(0x3E, 0x34, 0x22))
    val flashToward: Color = JBColor(Color(0xFF, 0xFF, 0xFF), Color(0xE8, 0xF6, 0xEE))
    val barFill: Color = JBColor(Color(255, 255, 255, 210), Color(32, 36, 42, 220))
    val barBorder: Color = JBColor(Color(0, 0, 0, 28), Color(255, 255, 255, 32))
    val barTrack: Color = JBColor(Color(0, 0, 0, 18), Color(255, 255, 255, 28))
    val barProgress: Color
        get() = accent()
    val captionText: Color = JBColor(Color(0x1F, 0x23, 0x28), Color(0xE8, 0xEE, 0xF4))
    val unsavedDot: Color = JBColor(Color(0xD9, 0x8A, 0x1C), Color(0xE0, 0xB0, 0x50))
    val mutedText: Color = JBColor(Color(0x6E, 0x77, 0x81), Color(0x8B, 0x94, 0x9E))
    val badgeFill: Color = JBColor(Color(0xE8, 0xEC, 0xF1), Color(0x2E, 0x34, 0x3B))
    val badgeText: Color = JBColor(Color(0x3D, 0x44, 0x4D), Color(0xD0, 0xD7, 0xDE))
    val captureDot: Color = JBColor(Color(0x2F, 0x9E, 0x5A), Color(0x6F, 0xC2, 0x8E))
    val idleDot: Color = JBColor(Color(0xB0, 0xB8, 0xC2), Color(0x6E, 0x76, 0x81))
    val rowHover: Color = JBColor(Color(0, 0, 0, 12), Color(255, 255, 255, 14))
    val kindAdded: Color = JBColor(Color(0x3E, 0x8F, 0x62), Color(0x7D, 0xCA, 0xA0))
    val kindDeleted: Color = JBColor(Color(0xA1, 0x5C, 0x56), Color(0xD7, 0xA2, 0x9C))

    /** One quiet accent, mixed from the theme focus color toward a neutral gray. */
    val kindModified: Color
        get() = accent()

    val rowSelection: Color
        get() = Motion.withAlpha(accent(), if (JBColor.isBright()) 0.16f else 0.28f)
    val modifiedBackgroundLight: Color = Color(0xEE, 0xF1, 0xF4)
    val modifiedBackgroundDark: Color = Color(0x2A, 0x2E, 0x34)
    val modifiedGutterLight: Color = Color(0x8A, 0x9A, 0xAA)
    val modifiedGutterDark: Color = Color(0x8E, 0x9A, 0xA8)
    val headerFill: Color = JBColor(Color(255, 255, 255, 210), Color(255, 255, 255, 16))
    val headerBorder: Color = JBColor(Color(0, 0, 0, 22), Color(255, 255, 255, 28))
    val cardFill: Color = JBColor(Color(0xF6, 0xF8, 0xFA), Color(255, 255, 255, 16))
    val cardLine: Color = JBColor(Color(0, 0, 0, 22), Color(255, 255, 255, 28))
    val chipFill: Color = JBColor(Color(0, 0, 0, 10), Color(255, 255, 255, 18))

    val chipAcceptFillLight: Color = Color(0xE7, 0xF6, 0xEC)
    val chipAcceptFillDark: Color = Color(0x1C, 0x33, 0x28)
    val chipAcceptFill: Color = JBColor(chipAcceptFillLight, chipAcceptFillDark)
    val chipAcceptFillHover: Color = JBColor(Color(0xD7, 0xF0, 0xE0), Color(0x24, 0x40, 0x32))
    val chipAcceptTextLight: Color = Color(0x1A, 0x7F, 0x37)
    val chipAcceptTextDark: Color = Color(0x7D, 0xD3, 0xA0)
    val chipAcceptText: Color = JBColor(chipAcceptTextLight, chipAcceptTextDark)
    val chipAcceptBorderLight: Color = Color(0x8F, 0xC9, 0xA4)
    val chipAcceptBorderDark: Color = Color(0x3D, 0x7A, 0x58)
    val chipAcceptBorder: Color = JBColor(chipAcceptBorderLight, chipAcceptBorderDark)
    val chipRejectFillLight: Color = Color(0xF3, 0xF4, 0xF6)
    val chipRejectFillDark: Color = Color(0x2C, 0x2F, 0x34)
    val chipRejectFill: Color = JBColor(chipRejectFillLight, chipRejectFillDark)
    val chipRejectFillHover: Color = JBColor(Color(0, 0, 0, 16), Color(255, 255, 255, 20))
    val chipRejectTextLight: Color = Color(0x5C, 0x65, 0x70)
    val chipRejectTextDark: Color = Color(0xC2, 0xC8, 0xD0)
    val chipRejectText: Color = JBColor(chipRejectTextLight, chipRejectTextDark)
    val chipRejectBorderLight: Color = Color(0xD0, 0xD7, 0xDE)
    val chipRejectBorderDark: Color = Color(0x6E, 0x76, 0x81)
    val chipRejectBorder: Color = JBColor(chipRejectBorderLight, chipRejectBorderDark)

    fun chipFill(control: HunkControl, hover: Float, pressed: Boolean): Color {
        val amount = if (pressed) 1f else hover.coerceIn(0f, 1f)
        return when (control) {
            HunkControl.ACCEPT -> mixNamed(chipAcceptFill, chipAcceptFillHover, amount)
            HunkControl.REJECT, HunkControl.PREVIOUS, HunkControl.NEXT -> mixNamed(chipRejectFill, chipRejectFillHover, amount)
            HunkControl.DIFF -> mixNamed(ghostFill, ghostFillHover, amount)
        }
    }

    fun chipBorder(control: HunkControl, strong: Boolean): Color {
        return when (control) {
            HunkControl.ACCEPT -> if (strong) chipAcceptText else chipAcceptBorder
            else -> chipRejectBorder
        }
    }

    fun chipText(control: HunkControl): Color {
        return when (control) {
            HunkControl.ACCEPT -> chipAcceptText
            else -> chipRejectText
        }
    }

    fun pillFill(control: HunkControl, hover: Float, pressed: Boolean): Color {
        val amount = hover.coerceIn(0f, 1f)
        return when (control) {
            HunkControl.ACCEPT -> mixNamed(
                acceptFill,
                if (pressed) acceptFillPressed else acceptFillHover,
                if (pressed) 1f else amount,
            )
            HunkControl.REJECT, HunkControl.PREVIOUS, HunkControl.NEXT -> mixNamed(
                rejectFill,
                if (pressed) rejectFillPressed else rejectFillHover,
                if (pressed) 1f else amount,
            )
            HunkControl.DIFF -> mixNamed(ghostFill, ghostFillHover, if (pressed) 1f else amount)
        }
    }

    fun pillText(control: HunkControl, hover: Float): Color {
        return when (control) {
            HunkControl.ACCEPT -> acceptText
            HunkControl.REJECT, HunkControl.PREVIOUS, HunkControl.NEXT -> mixNamed(rejectText, rejectTextHover, hover.coerceIn(0f, 1f))
            HunkControl.DIFF -> ghostText
        }
    }

    private fun mixNamed(from: Color, to: Color, amount: Float): Color = Motion.mix(from, to, amount)

    private fun accent(): Color {
        val focus = JBUI.CurrentTheme.Focus.focusColor()
        val neutral = if (JBColor.isBright()) Color(0x4F, 0x5D, 0x6E) else Color(0xC5, 0xCD, 0xD6)
        return mix(neutral, Color(focus.red, focus.green, focus.blue), 0.40f)
    }

    /** Used when [DiffColors.DIFF_DELETED] has no reddish background. */
    val fallbackDeletedBackgroundLight: Color = Color(0xF6, 0xE6, 0xE4)
    val fallbackDeletedBackgroundDark: Color = Color(0x3E, 0x2E, 0x2E)
    val fallbackDeletedGutterLight: Color = Color(0xD7, 0xA8, 0xA3)
    val fallbackDeletedGutterDark: Color = Color(0x8C, 0x6A, 0x66)

    /** Used when the scheme has no green [DiffColors.DIFF_INSERTED] or [DiffColors.DIFF_MODIFIED] color. */
    val fallbackAddedBackgroundLight: Color = Color(0xE6, 0xF4, 0xEA)
    val fallbackAddedBackgroundDark: Color = Color(0x24, 0x3A, 0x32)
    val fallbackAddedGutterLight: Color = Color(0x5F, 0xA8, 0x72)
    val fallbackAddedGutterDark: Color = Color(0x4A, 0x8F, 0x64)

    fun addedBackground(editor: Editor): Color = green(editor, background = true)

    fun addedGutter(editor: Editor): Color = green(editor, background = false)

    fun modifiedBackground(editor: Editor): Color {
        return if (dark(editor)) modifiedBackgroundDark else modifiedBackgroundLight
    }

    fun modifiedGutter(editor: Editor): Color {
        return if (dark(editor)) modifiedGutterDark else modifiedGutterLight
    }

    fun lineTint(editor: Editor, kind: HunkKind): Color {
        val full = if (kind == HunkKind.MODIFIED) modifiedBackground(editor) else addedBackground(editor)
        // Opaque mix. A translucent highlighter is painted again after the line
        // end with its raw RGB, which shows up as a saturated block.
        return opaqueTint(full, editor.colorsScheme.defaultBackground, ReviewTheme.LINE_TINT)
    }

    /** Mix [amount] of [color] into [background] and keep the result opaque. */
    fun opaqueTint(color: Color, background: Color, amount: Float): Color {
        val base = Color(background.red, background.green, background.blue)
        val ink = Color(color.red, color.green, color.blue)
        return Motion.mix(base, ink, amount)
    }

    fun wordTint(editor: Editor, kind: HunkKind): Color {
        val full = if (kind == HunkKind.MODIFIED) modifiedGutter(editor) else addedGutter(editor)
        return Motion.withAlpha(full, ReviewTheme.WORD_TINT)
    }

    fun gutterFor(editor: Editor, kind: HunkKind): Color {
        return when (kind) {
            HunkKind.DELETED -> deletedGutter(editor)
            HunkKind.MODIFIED -> modifiedGutter(editor)
            HunkKind.ADDED -> addedGutter(editor)
        }
    }

    fun deletedBackground(editor: Editor): Color {
        return deletedBackgroundColor(
            color(editor, DiffColors.DIFF_DELETED, background = true),
            editor.colorsScheme.defaultBackground,
            dark(editor),
        )
    }

    fun deletedGutter(editor: Editor): Color {
        return deletedGutterColor(
            color(editor, DiffColors.DIFF_DELETED, background = false),
            editor.colorsScheme.defaultBackground,
            dark(editor),
        )
    }

    fun deletedBackgroundColor(schemeColor: Color?, editorBackground: Color, dark: Boolean): Color {
        if (schemeColor != null && reddish(schemeColor)) {
            return tame(schemeColor, editorBackground)
        }
        return if (dark) fallbackDeletedBackgroundDark else fallbackDeletedBackgroundLight
    }

    fun deletedGutterColor(schemeColor: Color?, editorBackground: Color, dark: Boolean): Color {
        if (schemeColor != null && reddish(schemeColor)) {
            return tame(schemeColor, editorBackground)
        }
        return if (dark) fallbackDeletedGutterDark else fallbackDeletedGutterLight
    }

    fun deletedForeground(editor: Editor): Color = editor.colorsScheme.defaultForeground

    fun dark(editor: Editor): Boolean {
        val color = editor.colorsScheme.defaultBackground
        val luminance = 0.2126 * color.red + 0.7152 * color.green + 0.0722 * color.blue
        return luminance < 128.0
    }

    fun reddish(color: Color): Boolean = color.red > color.green + 8 && color.red > color.blue + 8

    private fun green(editor: Editor, background: Boolean): Color {
        for (key in listOf(DiffColors.DIFF_INSERTED, DiffColors.DIFF_MODIFIED)) {
            val scheme = color(editor, key, background)
            if (scheme != null && greenish(scheme)) {
                return tame(scheme, editor.colorsScheme.defaultBackground)
            }
        }
        return if (background) {
            if (dark(editor)) fallbackAddedBackgroundDark else fallbackAddedBackgroundLight
        } else if (dark(editor)) {
            fallbackAddedGutterDark
        } else {
            fallbackAddedGutterLight
        }
    }

    private fun greenish(color: Color): Boolean = color.green > color.red + 8 && color.green >= color.blue

    private fun color(editor: Editor, key: TextAttributesKey, background: Boolean): Color? {
        val attributes = attributes(editor, key) ?: return null
        return if (background) attributes.backgroundColor else attributes.errorStripeColor
    }

    private fun attributes(editor: Editor, key: TextAttributesKey): TextAttributes? {
        return editor.colorsScheme.getAttributes(key)
    }

    /**
     * Leaves ordinary scheme colors alone. A neon color (bright and highly
     * saturated) is mixed toward the editor background until it is a tint.
     */
    private fun tame(color: Color, toward: Color): Color {
        val softened = mix(color, toward, 0.35f)
        if (chroma(softened) <= MAX_CHROMA) {
            return softened
        }
        var current = softened
        repeat(4) {
            if (chroma(current) <= MAX_CHROMA) {
                return current
            }
            current = mix(current, toward, 0.35f)
        }
        return current
    }

    private fun chroma(color: Color): Int {
        return max(color.red, max(color.green, color.blue)) - min(color.red, min(color.green, color.blue))
    }

    private fun mix(from: Color, to: Color, toward: Float): Color {
        val amount = toward.coerceIn(0f, 1f)
        fun channel(start: Int, end: Int): Int = (start + (end - start) * amount).toInt().coerceIn(0, 255)
        return Color(channel(from.red, to.red), channel(from.green, to.green), channel(from.blue, to.blue))
    }

    private const val MAX_CHROMA: Int = 42
}
