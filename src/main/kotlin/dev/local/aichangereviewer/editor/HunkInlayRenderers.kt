package dev.local.aichangereviewer.editor

import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.Project
import dev.local.aichangereviewer.session.ReviewSessionService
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

    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
        val metrics = metrics(inlay.editor)
        val widest = lines.maxOfOrNull { metrics.stringWidth(it) } ?: 0
        return widest + 28
    }

    override fun calcHeightInPixels(inlay: Inlay<*>): Int {
        val lineHeight = inlay.editor.lineHeight.coerceAtLeast(16)
        return lineHeight * lines.size.coerceAtLeast(1)
    }

    override fun paint(inlay: Inlay<*>, graphics: Graphics, targetRegion: Rectangle, textAttributes: TextAttributes) {
        val editor = inlay.editor
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            canvas.color = ReviewColors.deletedBackground
            canvas.fillRect(targetRegion.x, targetRegion.y, targetRegion.width, targetRegion.height)
            canvas.color = ReviewColors.deletedGutter
            canvas.fillRect(targetRegion.x, targetRegion.y, 4, targetRegion.height)
            canvas.font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
            canvas.color = ReviewColors.deletedForeground
            val metrics = canvas.fontMetrics
            val lineHeight = editor.lineHeight.coerceAtLeast(16)
            var baseline = targetRegion.y + metrics.ascent + ((lineHeight - metrics.height) / 2).coerceAtLeast(0)
            for (line in lines) {
                val textX = targetRegion.x + 12
                canvas.drawString(line, textX, baseline)
                val width = metrics.stringWidth(line).coerceAtLeast(8)
                val strike = baseline - metrics.ascent / 3
                canvas.drawLine(textX, strike, textX + width, strike)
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
 * Clicks call [ReviewSessionService], so the M2 conflict checks and notifications
 * stay on that path. The renderer does not edit the document.
 */
internal class ReviewControlsRenderer(
    val path: String,
    val hunkId: String,
) : EditorCustomElementRenderer {
    fun layout(editor: Editor): List<ControlBox> {
        val metrics = metrics(editor)
        var x = 4
        val boxes = ArrayList<ControlBox>(LABELS.size)
        for ((control, label) in LABELS) {
            val width = maxOf(48, metrics.stringWidth(label) + 16)
            boxes.add(ControlBox(control, x, width))
            x += width + GAP
        }
        return boxes
    }

    fun controlAt(editor: Editor, relativeX: Int): HunkControl? {
        return layout(editor).firstOrNull { relativeX >= it.x && relativeX < it.x + it.width }?.control
    }

    fun perform(project: Project, control: HunkControl) {
        val service = project.service<ReviewSessionService>()
        when (control) {
            HunkControl.ACCEPT -> service.acceptHunk(path, hunkId)
            HunkControl.REJECT -> service.rejectHunk(path, hunkId)
            HunkControl.DIFF -> {
                val change = service.changes.firstOrNull { it.path == path } ?: return
                ReviewDiff.show(project, change)
            }
        }
    }

    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
        val boxes = layout(inlay.editor)
        val last = boxes.last()
        return last.x + last.width + 4
    }

    override fun calcHeightInPixels(inlay: Inlay<*>): Int {
        return inlay.editor.lineHeight.coerceAtLeast(18)
    }

    override fun paint(inlay: Inlay<*>, graphics: Graphics, targetRegion: Rectangle, textAttributes: TextAttributes) {
        val editor = inlay.editor
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            canvas.font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
            val metrics = canvas.fontMetrics
            val boxes = layout(editor)
            val height = (targetRegion.height - 4).coerceAtLeast(metrics.height + 2)
            val y = targetRegion.y + 2
            for ((control, label) in LABELS) {
                val box = boxes.first { it.control == control }
                canvas.color = ReviewColors.buttonBackground
                canvas.fillRoundRect(targetRegion.x + box.x, y, box.width, height, 8, 8)
                canvas.color = ReviewColors.buttonBorder
                canvas.drawRoundRect(targetRegion.x + box.x, y, box.width, height, 8, 8)
                canvas.color = ReviewColors.buttonForeground
                val textX = targetRegion.x + box.x + (box.width - metrics.stringWidth(label)) / 2
                val textY = y + (height - metrics.height) / 2 + metrics.ascent
                canvas.drawString(label, textX, textY)
            }
        } finally {
            canvas.dispose()
        }
    }

    private fun metrics(editor: Editor): FontMetrics {
        val font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
        return editor.contentComponent.getFontMetrics(font)
    }

    companion object {
        private const val GAP: Int = 6
        val LABELS: List<Pair<HunkControl, String>> = listOf(
            HunkControl.ACCEPT to "Accept",
            HunkControl.REJECT to "Reject",
            HunkControl.DIFF to "Show diff",
        )
    }
}
