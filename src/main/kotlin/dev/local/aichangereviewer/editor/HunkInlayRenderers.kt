package dev.local.aichangereviewer.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.local.aichangereviewer.actions.ReviewActionIds
import java.awt.AlphaComposite
import java.awt.Cursor
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints

internal enum class HunkControl {
    ACCEPT,
    REJECT,
    DIFF,
}

/**
 * Draws baseline lines that are no longer in the document.
 *
 * The text lives only in this renderer. [paint] does not call
 * [com.intellij.openapi.editor.Document.replaceString] or `setText`.
 */
internal class DeletedLinesRenderer(
    val sourceText: String,
) : EditorCustomElementRenderer {
    val lines: List<String> = visualLines(sourceText)

    /** 1 shows every line. Exit animation shrinks this and calls [Inlay.update]. */
    var reveal: Float = 1f

    /** 1 is the settled red. Enter and exit fade this. */
    var opacity: Float = 1f

    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
        val metrics = metrics(inlay.editor)
        val widest = lines.maxOfOrNull { metrics.stringWidth(it) } ?: 0
        return widest + 28
    }

    override fun calcHeightInPixels(inlay: Inlay<*>): Int {
        val full = fullHeight(inlay.editor)
        if (reveal >= 0.999f) {
            return full
        }
        // A zero-height block inlay is dropped by the editor, so the last pixel
        // stays until the decoration disposes the inlay.
        return (full * reveal.coerceIn(0f, 1f)).toInt().coerceIn(1, full)
    }

    fun fullHeight(editor: Editor): Int {
        val lineHeight = editor.lineHeight.coerceAtLeast(16)
        return lineHeight * lines.size.coerceAtLeast(1)
    }

    override fun paint(inlay: Inlay<*>, graphics: Graphics, targetRegion: Rectangle, textAttributes: TextAttributes) {
        val editor = inlay.editor
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val shown = opacity.coerceIn(0f, 1f)
            if (shown < 0.999f) {
                canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, shown)
            }
            canvas.color = ReviewColors.deletedBackground(editor)
            canvas.fillRect(targetRegion.x, targetRegion.y, targetRegion.width, targetRegion.height)
            canvas.color = ReviewColors.deletedGutter(editor)
            canvas.fillRect(targetRegion.x, targetRegion.y, 4, targetRegion.height)
            canvas.font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
            // Normal editor text on the red fill. textAttributes is ignored on
            // purpose: a strikeout effect from the caret line must not cross the deleted text.
            canvas.color = ReviewColors.deletedForeground(editor)
            val metrics = canvas.fontMetrics
            val lineHeight = editor.lineHeight.coerceAtLeast(16)
            var baseline = targetRegion.y + metrics.ascent + ((lineHeight - metrics.height) / 2).coerceAtLeast(0)
            for (line in lines) {
                if (baseline > targetRegion.y + targetRegion.height) {
                    break
                }
                canvas.drawString(line, targetRegion.x + 12, baseline)
                baseline += lineHeight
            }
        } finally {
            canvas.dispose()
        }
    }

    companion object {
        fun visualLines(text: String): List<String> {
            if (text.isEmpty()) {
                return emptyList()
            }
            val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
            val parts = normalized.split('\n')
            return if (parts.size > 1 && parts.last().isEmpty()) parts.dropLast(1) else parts
        }

        private fun metrics(editor: Editor): FontMetrics {
            val font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
            return editor.contentComponent.getFontMetrics(font)
        }
    }
}

internal data class ControlBox(
    val control: HunkControl,
    val x: Int,
    val width: Int,
)

/**
 * Accept / Reject / Show diff painted beside a hunk.
 *
 * Clicks call [ReviewOperations], the same path as the keymap actions.
 * That path calls [dev.local.aichangereviewer.session.ReviewSessionService], so the
 * M2 conflict checks and notifications stay in one place. The renderer does not
 * edit the document.
 */
internal class ReviewControlsRenderer(
    val path: String,
    val hunkId: String,
) : EditorCustomElementRenderer {
    val hover: HoverMixer = HoverMixer()

    /** Fades the cluster in and out with the hunk. */
    var reveal: Float = 1f

    fun layout(editor: Editor): List<ControlBox> {
        val metrics = metrics(editor)
        var x = JBUI.scale(2)
        val boxes = ArrayList<ControlBox>(LABELS.size)
        val pad = JBUI.scale(12)
        for ((control, label) in LABELS) {
            val minWidth = if (control == HunkControl.DIFF) JBUI.scale(64) else JBUI.scale(56)
            val width = maxOf(minWidth, metrics.stringWidth(label) + pad * 2)
            boxes.add(ControlBox(control, x, width))
            x += width + JBUI.scale(GAP)
        }
        return boxes
    }

    fun controlAt(editor: Editor, relativeX: Int): HunkControl? {
        return layout(editor).firstOrNull { relativeX >= it.x && relativeX < it.x + it.width }?.control
    }

    fun tooltip(control: HunkControl): String {
        val label = LABELS.first { it.first == control }.second
        val shortcut = KeymapUtil.getFirstKeyboardShortcutText(actionId(control))
        return if (shortcut.isBlank()) label else "$label ($shortcut)"
    }

    fun perform(project: Project, control: HunkControl) {
        when (control) {
            HunkControl.ACCEPT -> ReviewOperations.acceptHunk(project, path, hunkId)
            HunkControl.REJECT -> ReviewOperations.rejectHunk(project, path, hunkId)
            HunkControl.DIFF -> ReviewOperations.showDiff(project, path)
        }
    }

    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
        val boxes = layout(inlay.editor)
        val last = boxes.last()
        return last.x + last.width + JBUI.scale(8)
    }

    override fun calcHeightInPixels(inlay: Inlay<*>): Int {
        return maxOf(inlay.editor.lineHeight, JBUI.scale(26))
    }

    override fun paint(inlay: Inlay<*>, graphics: Graphics, targetRegion: Rectangle, textAttributes: TextAttributes) {
        val editor = inlay.editor
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val shown = reveal.coerceIn(0f, 1f)
            if (shown < 0.999f) {
                canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, shown)
            }
            canvas.font = buttonFont(editor)
            val metrics = canvas.fontMetrics
            val boxes = layout(editor)
            val now = System.currentTimeMillis()
            val pillHeight = (targetRegion.height - JBUI.scale(8)).coerceIn(metrics.height + JBUI.scale(4), JBUI.scale(24))
            val y = targetRegion.y + (targetRegion.height - pillHeight) / 2
            val arc = pillHeight
            for ((control, label) in LABELS) {
                val box = boxes.first { it.control == control }
                val hoverAmount = hover.amount(control, now)
                val pressed = hover.isPressed(control)
                val x = targetRegion.x + box.x
                canvas.color = ReviewColors.pillFill(control, hoverAmount, pressed)
                canvas.fillRoundRect(x, y, box.width, pillHeight, arc, arc)
                if (control != HunkControl.DIFF || hoverAmount > 0.04f) {
                    canvas.color = ReviewColors.pillBorder
                    canvas.drawRoundRect(x, y, box.width - 1, pillHeight - 1, arc, arc)
                }
                canvas.color = ReviewColors.pillText(control, hoverAmount)
                val textX = x + (box.width - metrics.stringWidth(label)) / 2
                val textY = y + (pillHeight - metrics.height) / 2 + metrics.ascent
                canvas.drawString(label, textX, textY)
            }
        } finally {
            canvas.dispose()
        }
    }

    private fun metrics(editor: Editor): FontMetrics {
        return editor.contentComponent.getFontMetrics(buttonFont(editor))
    }

    companion object {
        private const val GAP: Int = 6
        val HAND: Cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        val LABELS: List<Pair<HunkControl, String>> = listOf(
            HunkControl.ACCEPT to "Accept",
            HunkControl.REJECT to "Reject",
            HunkControl.DIFF to "Show diff",
        )

        fun buttonFont(editor: Editor): Font {
            val size = editor.colorsScheme.editorFontSize.toFloat().coerceIn(11f, 15f)
            return UIUtil.getLabelFont().deriveFont(Font.PLAIN, size)
        }

        fun actionId(control: HunkControl): String {
            return when (control) {
                HunkControl.ACCEPT -> ReviewActionIds.ACCEPT_CHANGE_AT_CARET
                HunkControl.REJECT -> ReviewActionIds.REJECT_CHANGE_AT_CARET
                HunkControl.DIFF -> ReviewActionIds.SHOW_DIFF_AT_CARET
            }
        }
    }
}
