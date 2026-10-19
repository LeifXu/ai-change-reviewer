package dev.local.aichangereviewer.editor

import com.intellij.openapi.diff.DiffColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.ui.JBColor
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
        val brightest = maxOf(color.red, color.green, color.blue)
        if (chroma(color) <= MAX_CHROMA || brightest < NEON_CHANNEL) {
            return color
        }
        var current = color
        repeat(6) {
            if (chroma(current) <= MAX_CHROMA) {
                return current
            }
            current = mix(current, toward, 0.4f)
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

    private const val MAX_CHROMA: Int = 64
    private const val NEON_CHANNEL: Int = 180
}
