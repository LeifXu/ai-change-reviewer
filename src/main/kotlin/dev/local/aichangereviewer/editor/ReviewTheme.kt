package dev.local.aichangereviewer.editor

import com.intellij.util.ui.UIUtil
import java.awt.Font

/**
 * Shared radii, spacing, and type for the review chrome.
 *
 * Sizes follow the IDE label font so HiDPI scaling stays with the platform.
 * 13 is the label size (regular and semibold). Meta is two points smaller, never below 11.
 */
internal object ReviewTheme {
    const val RADIUS_SM: Int = 6
    const val RADIUS_MD: Int = 10
    const val RADIUS_LG: Int = 12
    const val SPACE_XS: Int = 4
    const val SPACE_SM: Int = 8
    const val SPACE_MD: Int = 12
    const val SPACE_LG: Int = 16

    /** Line tint is a hint. Word spans use a stronger alpha of the same hue. */
    const val LINE_TINT: Float = 0.10f
    const val WORD_TINT: Float = 0.28f
    const val SURFACE_ALPHA: Float = 0.92f
    const val ENTER_SLIDE_PX: Int = 6
    const val GUTTER_PX: Int = 3

    fun regular(): Font = UIUtil.getLabelFont().deriveFont(Font.PLAIN)

    fun semibold(): Font = UIUtil.getLabelFont().deriveFont(Font.BOLD)

    fun meta(): Font {
        val base = UIUtil.getLabelFont()
        return base.deriveFont(Font.PLAIN, (base.size2D - 2f).coerceAtLeast(11f))
    }
}
