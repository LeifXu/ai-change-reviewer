package dev.local.aichangereviewer.editor

import com.intellij.ui.JBColor
import java.awt.Color

/**
 * Editor colors for a pending hunk.
 *
 * Added and modified current lines use a green background. Deleted baseline text,
 * which is drawn in an inlay and never inserted into the document, uses red.
 * Each pair is a light-theme color and a dark-theme color.
 */
internal object ReviewColors {
    val addedBackground: Color = JBColor(Color(0xC8, 0xF7, 0xC5), Color(0x1B, 0x43, 0x32))
    val addedGutter: Color = JBColor(Color(0x2E, 0xA0, 0x43), Color(0x3F, 0xB9, 0x50))
    val deletedBackground: Color = JBColor(Color(0xFF, 0xD7, 0xD5), Color(0x5C, 0x1F, 0x1A))
    val deletedForeground: Color = JBColor(Color(0x82, 0x0D, 0x0D), Color(0xFF, 0xB4, 0xAB))
    val deletedGutter: Color = JBColor(Color(0xCF, 0x22, 0x2E), Color(0xF8, 0x51, 0x49))
    val buttonBackground: Color = JBColor(Color(0xF6, 0xF8, 0xFA), Color(0x2D, 0x33, 0x3B))
    val buttonForeground: Color = JBColor(Color(0x1F, 0x23, 0x28), Color(0xE6, 0xED, 0xF3))
    val buttonBorder: Color = JBColor(Color(0xD0, 0xD7, 0xDE), Color(0x6E, 0x76, 0x81))
}
