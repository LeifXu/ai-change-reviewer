package dev.local.aichangereviewer.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.LineMarkerRenderer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Disposer
import dev.local.aichangereviewer.session.FileChange
import dev.local.aichangereviewer.session.HunkKind
import dev.local.aichangereviewer.session.ReviewHunk
import java.awt.Graphics

/**
 * Highlighters and inlays for one editor.
 *
 * Green ranges mark added or modified lines that are still in the document.
 * Deleted baseline text is a block inlay. Neither path writes the document.
 * Offsets are taken from the session hunk; a slice that no longer matches the
 * document is skipped until the session recomputes it.
 */
internal class EditorDecorations(
    private val editor: Editor,
) : Disposable {
    var disposed: Boolean = false
        private set

    private val greenMarks = ArrayList<GreenMark>()
    private val deletedMarks = ArrayList<DeletedMark>()
    private val controlMarks = ArrayList<ControlMark>()
    private val highlighters = ArrayList<RangeHighlighter>()
    private val inlays = ArrayList<Inlay<*>>()

    val green: List<GreenMark>
        get() = greenMarks.toList()

    val deleted: List<DeletedMark>
        get() = deletedMarks.toList()

    val controls: List<ControlMark>
        get() = controlMarks.toList()

    fun apply(change: FileChange) {
        if (disposed || editor.isDisposed) {
            return
        }
        clearMarkers()
        val document = editor.document
        for (hunk in change.hunks) {
            if (!fits(document.textLength, document.charsSequence, hunk)) {
                continue
            }
            if (hunk.kind != HunkKind.DELETED && hunk.endLine2 > hunk.startLine2) {
                addGreen(hunk)
            }
            if (hunk.kind == HunkKind.DELETED) {
                addGutter(hunk, ReviewColors.deletedGutter(editor), "Deleted")
            }
            if (hunk.kind != HunkKind.ADDED) {
                val lines = DeletedLinesRenderer.visualLines(hunk.baselineText)
                if (lines.isNotEmpty()) {
                    addDeleted(hunk)
                }
            }
            addControls(change.path, hunk)
        }
    }

    override fun dispose() {
        if (disposed) {
            return
        }
        disposed = true
        if (!editor.isDisposed) {
            clearMarkers()
        } else {
            greenMarks.clear()
            deletedMarks.clear()
            controlMarks.clear()
            highlighters.clear()
            inlays.clear()
        }
    }

    private fun addGreen(hunk: ReviewHunk) {
        val range = changedLineOffsets(hunk) ?: return
        val attributes = TextAttributes()
        attributes.backgroundColor = ReviewColors.addedBackground(editor)
        // LINES_IN_RANGE paints every line the interval touches, including a line
        // whose start offset is the exclusive end. endOffset2 sits on the next
        // line, so the highlight has to stop at the last changed line's content.
        val highlighter = editor.markupModel.addRangeHighlighter(
            range.first,
            range.second,
            HighlighterLayer.ADDITIONAL_SYNTAX,
            attributes,
            HighlighterTargetArea.LINES_IN_RANGE,
        )
        highlighter.putUserData(EditorReviewKeys.HUNK_ID, hunk.id)
        highlighter.putUserData(EditorReviewKeys.ROLE, EditorReviewKeys.GREEN)
        val gutter = ReviewColors.addedGutter(editor)
        highlighter.setErrorStripeMarkColor(gutter)
        highlighter.errorStripeTooltip = "Added"
        highlighter.lineMarkerRenderer = gutterBar(gutter)
        highlighters.add(highlighter)
        greenMarks.add(GreenMark(hunk.id, highlighter.startOffset, highlighter.endOffset))
    }

    private fun addGutter(hunk: ReviewHunk, color: java.awt.Color, tooltip: String) {
        val line = lineOf(hunk.startOffset2) ?: return
        val highlighter = editor.markupModel.addLineHighlighter(
            line,
            HighlighterLayer.ADDITIONAL_SYNTAX,
            TextAttributes(),
        )
        highlighter.putUserData(EditorReviewKeys.HUNK_ID, hunk.id)
        highlighter.putUserData(EditorReviewKeys.ROLE, EditorReviewKeys.GUTTER)
        highlighter.setErrorStripeMarkColor(color)
        highlighter.errorStripeTooltip = tooltip
        highlighter.lineMarkerRenderer = gutterBar(color)
        highlighters.add(highlighter)
    }

    private fun addDeleted(hunk: ReviewHunk) {
        val offset = hunk.startOffset2.coerceIn(0, editor.document.textLength)
        val renderer = DeletedLinesRenderer(hunk.baselineText)
        val inlay = editor.inlayModel.addBlockElement(
            offset,
            true,
            true,
            DELETED_PRIORITY,
            renderer,
        ) ?: return
        inlay.putUserData(EditorReviewKeys.HUNK_ID, hunk.id)
        inlay.putUserData(EditorReviewKeys.ROLE, EditorReviewKeys.DELETED)
        inlays.add(inlay)
        deletedMarks.add(DeletedMark(hunk.id, offset, hunk.baselineText))
    }

    private fun addControls(path: String, hunk: ReviewHunk) {
        val offset = controlOffset(hunk)
        val renderer = ReviewControlsRenderer(path = path, hunkId = hunk.id)
        val inlay = editor.inlayModel.addBlockElement(
            offset,
            true,
            true,
            CONTROLS_PRIORITY,
            renderer,
        ) ?: return
        inlay.putUserData(EditorReviewKeys.HUNK_ID, hunk.id)
        inlay.putUserData(EditorReviewKeys.ROLE, EditorReviewKeys.CONTROLS)
        inlays.add(inlay)
        controlMarks.add(ControlMark(hunk.id, offset, renderer))
    }

    /**
     * Inclusive content of the hunk's current lines: start line through endLine-1.
     *
     * The end is [com.intellij.openapi.editor.Document.getLineEndOffset], which
     * does not include the line separator and therefore does not land on the
     * following line. A pure deletion has an empty current range and returns null.
     */
    private fun changedLineOffsets(hunk: ReviewHunk): Pair<Int, Int>? {
        val document = editor.document
        if (hunk.endLine2 <= hunk.startLine2 || document.lineCount == 0) {
            return null
        }
        val startLine = hunk.startLine2.coerceIn(0, document.lineCount - 1)
        val lastLine = (hunk.endLine2 - 1).coerceIn(startLine, document.lineCount - 1)
        val start = document.getLineStartOffset(startLine)
        val end = document.getLineEndOffset(lastLine)
        if (end < start) {
            return null
        }
        return start to end
    }

    /**
     * Block inlay offset just after the last changed line.
     *
     * Shown above the following line when one exists, or at the document end
     * when the hunk reaches EOF (including a last line with no trailing newline).
     * A deletion has no current lines, so the anchor stays where the text was removed.
     */
    private fun controlOffset(hunk: ReviewHunk): Int {
        val document = editor.document
        val length = document.textLength
        if (hunk.kind == HunkKind.DELETED || hunk.endLine2 <= hunk.startLine2) {
            return hunk.startOffset2.coerceIn(0, length)
        }
        val after = hunk.endLine2
        return if (after in 0 until document.lineCount) {
            document.getLineStartOffset(after)
        } else {
            length
        }
    }

    private fun lineOf(offset: Int): Int? {
        val document = editor.document
        if (document.textLength == 0) {
            return 0
        }
        val clamped = offset.coerceIn(0, document.textLength)
        val line = editor.offsetToLogicalPosition(clamped).line
        return line.takeIf { it in 0 until document.lineCount }
    }

    private fun gutterBar(color: java.awt.Color): LineMarkerRenderer {
        return LineMarkerRenderer { _, graphics: Graphics, rectangle ->
            graphics.color = color
            val width = minOf(4, rectangle.width)
            graphics.fillRect(rectangle.x, rectangle.y, width, rectangle.height)
        }
    }

    private fun clearMarkers() {
        if (!editor.isDisposed) {
            for (highlighter in highlighters) {
                if (highlighter.isValid) {
                    editor.markupModel.removeHighlighter(highlighter)
                }
            }
            for (inlay in inlays) {
                if (inlay.isValid) {
                    Disposer.dispose(inlay)
                }
            }
        }
        highlighters.clear()
        inlays.clear()
        greenMarks.clear()
        deletedMarks.clear()
        controlMarks.clear()
    }

    private fun fits(length: Int, text: CharSequence, hunk: ReviewHunk): Boolean {
        val start = hunk.startOffset2
        val end = hunk.endOffset2
        if (start < 0 || end < start || end > length) {
            return false
        }
        if (start == end) {
            return hunk.currentText.isEmpty()
        }
        return text.subSequence(start, end).toString() == hunk.currentText
    }

    companion object {
        private const val DELETED_PRIORITY: Int = 100
        private const val CONTROLS_PRIORITY: Int = 300
    }
}

internal data class GreenMark(
    val hunkId: String,
    val start: Int,
    val end: Int,
)

internal data class DeletedMark(
    val hunkId: String,
    val offset: Int,
    val text: String,
)

internal data class ControlMark(
    val hunkId: String,
    val offset: Int,
    val renderer: ReviewControlsRenderer,
)
