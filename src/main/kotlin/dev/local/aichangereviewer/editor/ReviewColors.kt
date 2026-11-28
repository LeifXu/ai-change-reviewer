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
 * Semantic palette for editor diff highlights, inline hunk controls, and tool-window chrome.
 *
 * Editor diff fills prefer the active editor color scheme ([DiffColors.DIFF_INSERTED] and
 * [DiffColors.DIFF_DELETED]) and fall back to calm, low-saturation tints when the scheme
 * uses gray or missing values. Chrome uses a neutral graphite ramp paired with one quiet
 * IDE accent and restrained semantic green/red tokens.
 */
internal object ReviewColors {
    val buttonBackground: Color = JBColor(Color(0xF6, 0xF8, 0xFA), Color(0x2B, 0x2E, 0x33))
    val buttonForeground: Color = JBColor(Color(0x1F, 0x23, 0x28), Color(0xE6, 0xE8, 0xEB))
    val buttonBorder: Color = JBColor(Color(0xD0, 0xD7, 0xDE), Color(0x43, 0x48, 0x52))

    val acceptFill: Color = JBColor(Color(0xE6, 0xF5, 0xEB), Color(0x1D, 0x35, 0x28))
    val acceptFillHover: Color = JBColor(Color(0xD3, 0xED, 0xDC), Color(0x25, 0x45, 0x34))
    val acceptFillPressed: Color = JBColor(Color(0xBF, 0xE4, 0xCC), Color(0x18, 0x2D, 0x22))
    val acceptText: Color = JBColor(Color(0x16, 0x6E, 0x36), Color(0x74, 0xD4, 0x9B))

    val rejectFill: Color = JBColor(Color(0xF4, 0xF5, 0xF7), Color(0x2B, 0x2E, 0x34))
    val rejectFillHover: Color = JBColor(Color(0xFB, 0xE9, 0xE8), Color(0x43, 0x28, 0x2A))
    val rejectFillPressed: Color = JBColor(Color(0xF5, 0xD6, 0xD4), Color(0x36, 0x20, 0x22))
    val rejectText: Color = JBColor(Color(0x4B, 0x55, 0x63), Color(0xC9, 0xD1, 0xD9))
    val rejectTextHover: Color = JBColor(Color(0xB4, 0x2B, 0x2B), Color(0xF0, 0x98, 0x98))

    val ghostFill: Color = JBColor(Color(0, 0, 0, 0), Color(0, 0, 0, 0))
    val ghostFillHover: Color = JBColor(Color(0, 0, 0, 14), Color(255, 255, 255, 18))
    val segmentFill: Color = JBColor(Color(0, 0, 0, 12), Color(255, 255, 255, 16))
    val segmentFillHover: Color = JBColor(Color(0, 0, 0, 22), Color(255, 255, 255, 26))
    val ghostText: Color = JBColor(Color(0x57, 0x60, 0x6A), Color(0x9D, 0xA7, 0xB3))
    val pillBorder: Color = JBColor(Color(0, 0, 0, 24), Color(255, 255, 255, 30))

    val restoredBackground: Color = JBColor(Color(0xFF, 0xF4, 0xD8), Color(0x3E, 0x34, 0x22))
    val flashToward: Color = JBColor(Color(0xFF, 0xFF, 0xFF), Color(0xE8, 0xF6, 0xEE))

    val barFill: Color = JBColor(Color(255, 255, 255, 224), Color(32, 36, 42, 232))
    val barBorder: Color = JBColor(Color(0, 0, 0, 24), Color(255, 255, 255, 26))
    val barTrack: Color = JBColor(Color(0, 0, 0, 14), Color(255, 255, 255, 20))
    val barProgress: Color
        get() = accent()

    val captionText: Color = JBColor(Color(0x17, 0x1A, 0x1F), Color(0xEA, 0xEE, 0xF3))
    val secondaryText: Color = JBColor(Color(0x4E, 0x56, 0x62), Color(0xAA, 0xB2, 0xBE))
    val mutedText: Color = JBColor(Color(0x6E, 0x76, 0x81), Color(0x83, 0x8B, 0x96))
    val unsavedDot: Color = JBColor(Color(0xD9, 0x8A, 0x1C), Color(0xE0, 0xB0, 0x50))

    val hairline: Color = JBColor(Color(0, 0, 0, 18), Color(255, 255, 255, 20))
    val rowDivider: Color = JBColor(Color(0, 0, 0, 12), Color(255, 255, 255, 14))
    val indentGuide: Color = JBColor(Color(0, 0, 0, 26), Color(255, 255, 255, 24))
    val subtleSurface: Color = JBColor(Color(0xF3, 0xF5, 0xF8), Color(0x23, 0x25, 0x29))
    val headerSurface: Color = JBColor(Color(0xF7, 0xF8, 0xFA), Color(0x27, 0x29, 0x2D))

    val toolbarFill: Color = JBColor(Color(0xFB, 0xFC, 0xFD), Color(0x2B, 0x2E, 0x33))
    val toolbarBorder: Color = JBColor(Color(0xD2, 0xD8, 0xE0), Color(0x43, 0x48, 0x52))
    val toolbarDivider: Color = JBColor(Color(0, 0, 0, 20), Color(255, 255, 255, 24))
    val toolbarHover: Color = JBColor(Color(0, 0, 0, 14), Color(255, 255, 255, 18))
    val toolbarPressed: Color = JBColor(Color(0, 0, 0, 24), Color(255, 255, 255, 28))

    val badgeFill: Color = JBColor(Color(0xEB, 0xEE, 0xF3), Color(0x31, 0x35, 0x3C))
    val badgeText: Color = JBColor(Color(0x3D, 0x44, 0x4D), Color(0xC8, 0xD0, 0xD8))
    val captureDot: Color = JBColor(Color(0x26, 0x99, 0x54), Color(0x5B, 0xC4, 0x89))
    val idleDot: Color = JBColor(Color(0x9C, 0xA3, 0xAF), Color(0x6B, 0x72, 0x80))
    val captureChipFill: Color = JBColor(Color(0xE8, 0xF6, 0xED), Color(0x1E, 0x33, 0x27))
    val captureChipText: Color = JBColor(Color(0x18, 0x70, 0x38), Color(0x78, 0xD4, 0x9E))

    val rowHover: Color = JBColor(Color(0, 0, 0, 10), Color(255, 255, 255, 12))
    val rowActionFill: Color = JBColor(Color(0, 0, 0, 0), Color(0, 0, 0, 0))
    val rowActionHover: Color = JBColor(Color(0, 0, 0, 16), Color(255, 255, 255, 22))
    val rowAcceptHover: Color = JBColor(Color(0xDC, 0xF2, 0xE3), Color(0x23, 0x3D, 0x2E))
    val rowRejectHover: Color = JBColor(Color(0xFA, 0xE5, 0xE5), Color(0x41, 0x26, 0x28))

    val kindAdded: Color = JBColor(Color(0x1E, 0x7E, 0x45), Color(0x5B, 0xC4, 0x89))
    val kindDeleted: Color = JBColor(Color(0xC2, 0x3B, 0x3B), Color(0xE0, 0x73, 0x73))

    /** One quiet accent, mixed from the theme focus color toward a neutral slate. */
    val kindModified: Color
        get() = accent()

    val rowSelection: Color
        get() = Motion.withAlpha(accent(), if (JBColor.isBright()) 0.13f else 0.22f)

    val toolbarBorderActive: Color
        get() = Motion.mix(toolbarBorder, accent(), 0.55f)

    val modifiedBackgroundLight: Color = Color(0xD8, 0xE6, 0xFA)
    val modifiedBackgroundDark: Color = Color(0x24, 0x36, 0x50)
    val modifiedGutterLight: Color = Color(0x4B, 0x7F, 0xC7)
    val modifiedGutterDark: Color = Color(0x6B, 0x9E, 0xDF)

    val headerFill: Color = headerSurface
    val headerBorder: Color = hairline
    val cardFill: Color = subtleSurface
    val cardLine: Color = hairline
    val chipFill: Color = JBColor(Color(0, 0, 0, 10), Color(255, 255, 255, 16))

    val chipAcceptFillLight: Color = Color(0xE6, 0xF5, 0xEB)
    val chipAcceptFillDark: Color = Color(0x1D, 0x35, 0x28)
    val chipAcceptFill: Color = JBColor(chipAcceptFillLight, chipAcceptFillDark)
    val chipAcceptFillHover: Color = JBColor(Color(0xD3, 0xED, 0xDC), Color(0x25, 0x45, 0x34))
    val chipAcceptTextLight: Color = Color(0x16, 0x6E, 0x36)
    val chipAcceptTextDark: Color = Color(0x74, 0xD4, 0x9B)
    val chipAcceptText: Color = JBColor(chipAcceptTextLight, chipAcceptTextDark)
    val chipAcceptBorderLight: Color = Color(0x8E, 0xC8, 0xA4)
    val chipAcceptBorderDark: Color = Color(0x3A, 0x72, 0x53)
    val chipAcceptBorder: Color = JBColor(chipAcceptBorderLight, chipAcceptBorderDark)

    val chipRejectFillLight: Color = Color(0xF5, 0xF6, 0xF8)
    val chipRejectFillDark: Color = Color(0x2B, 0x2E, 0x33)
    val chipRejectFill: Color = JBColor(chipRejectFillLight, chipRejectFillDark)
    val chipRejectFillHover: Color = JBColor(Color(0xFB, 0xE9, 0xE8), Color(0x43, 0x28, 0x2A))
    val chipRejectTextLight: Color = Color(0x4B, 0x55, 0x63)
    val chipRejectTextDark: Color = Color(0xC5, 0xCC, 0xD4)
    val chipRejectText: Color = JBColor(chipRejectTextLight, chipRejectTextDark)
    val chipRejectBorderLight: Color = Color(0xD0, 0xD7, 0xDE)
    val chipRejectBorderDark: Color = Color(0x4B, 0x51, 0x5C)
    val chipRejectBorder: Color = JBColor(chipRejectBorderLight, chipRejectBorderDark)

    fun chipFill(control: HunkControl, hover: Float, pressed: Boolean): Color {
        val amount = if (pressed) 1f else hover.coerceIn(0f, 1f)
        return when (control) {
            HunkControl.ACCEPT -> mixNamed(
                chipAcceptFill,
                if (pressed) acceptFillPressed else chipAcceptFillHover,
                amount,
            )
            HunkControl.REJECT -> mixNamed(
                toolbarFill,
                if (pressed) rejectFillPressed else chipRejectFillHover,
                amount,
            )
            HunkControl.PREVIOUS, HunkControl.NEXT -> mixNamed(
                toolbarFill,
                if (pressed) toolbarPressed else toolbarHover,
                amount,
            )
            HunkControl.DIFF -> mixNamed(ghostFill, ghostFillHover, amount)
        }
    }

    fun chipBorder(control: HunkControl, strong: Boolean): Color {
        return when (control) {
            HunkControl.ACCEPT -> if (strong) chipAcceptText else chipAcceptBorder
            else -> chipRejectBorder
        }
    }

    fun chipText(control: HunkControl, hover: Float = 0f): Color {
        return when (control) {
            HunkControl.ACCEPT -> chipAcceptText
            HunkControl.REJECT -> mixNamed(chipRejectText, rejectTextHover, hover.coerceIn(0f, 1f))
            HunkControl.PREVIOUS, HunkControl.NEXT -> mixNamed(ghostText, captionText, hover.coerceIn(0f, 1f))
            HunkControl.DIFF -> ghostText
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
        val neutral = if (JBColor.isBright()) Color(0x3B, 0x62, 0x8F) else Color(0x88, 0xA8, 0xCE)
        return mix(neutral, Color(focus.red, focus.green, focus.blue), 0.55f)
    }

    /** Used when [DiffColors.DIFF_DELETED] has no reddish background. */
    val fallbackDeletedBackgroundLight: Color = Color(0xF8, 0xEA, 0xE8)
    val fallbackDeletedBackgroundDark: Color = Color(0x3B, 0x2B, 0x2D)
    val fallbackDeletedGutterLight: Color = Color(0xD6, 0x8F, 0x8A)
    val fallbackDeletedGutterDark: Color = Color(0x9E, 0x63, 0x61)

    /** Used when the scheme has no green [DiffColors.DIFF_INSERTED] or [DiffColors.DIFF_MODIFIED] color. */
    val fallbackAddedBackgroundLight: Color = Color(0xE6, 0xF4, 0xEA)
    val fallbackAddedBackgroundDark: Color = Color(0x24, 0x3A, 0x32)
    val fallbackAddedGutterLight: Color = Color(0x4F, 0xA2, 0x6B)
    val fallbackAddedGutterDark: Color = Color(0x4E, 0x9A, 0x6E)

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
     * Leaves ordinary scheme colors soft. A bright or saturated color is mixed
     * toward the editor background until it sits quietly under syntax colors.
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
