package dev.local.aichangereviewer.editor

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.util.ui.UIUtil
import java.awt.Font

/**
 * Shared radii, spacing, and typography tokens for the review UI.
 *
 * Spacing sits on a 4px grid. Radii follow JetBrains New UI proportions
 * (6px controls/rows, 8px cards/snippets, 10px panels). Font sizes track the
 * IDE label and editor fonts so HiDPI scaling stays with the platform.
 */
internal object ReviewTheme {
    const val RADIUS_SM: Int = 6
    const val RADIUS_MD: Int = 8
    const val RADIUS_LG: Int = 10
    const val SPACE_XS: Int = 4
    const val SPACE_SM: Int = 8
    const val SPACE_MD: Int = 12
    const val SPACE_LG: Int = 16

    /** Line tint is a calm, legible wash. Word spans deepen changed tokens. */
    const val LINE_TINT: Float = 0.14f
    const val WORD_TINT: Float = 0.28f
    const val SURFACE_ALPHA: Float = 0.94f
    const val ENTER_SLIDE_PX: Int = 6
    const val GUTTER_PX: Int = 3

    fun regular(): Font = UIUtil.getLabelFont().deriveFont(Font.PLAIN)

    fun semibold(): Font = UIUtil.getLabelFont().deriveFont(Font.BOLD)

    fun meta(): Font {
        val base = UIUtil.getLabelFont()
        return base.deriveFont(Font.PLAIN, (base.size2D - 2f).coerceAtLeast(11f))
    }

    fun mono(sizeDelta: Float = -1f): Font {
        val base = EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN)
        val labelSize = UIUtil.getLabelFont().size2D
        return base.deriveFont(Font.PLAIN, (labelSize + sizeDelta).coerceIn(10.5f, 13f))
    }
}
