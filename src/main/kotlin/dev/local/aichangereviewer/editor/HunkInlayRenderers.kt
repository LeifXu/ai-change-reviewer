package dev.local.aichangereviewer.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import javax.swing.SwingUtilities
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
    private val emphasis: List<Pair<Int, Int>> = emptyList(),
) : EditorCustomElementRenderer {
    val lines: List<String> = visualLines(sourceText)

    /** 1 shows every line. Exit animation shrinks this and calls [Inlay.update]. */
    var reveal: Float = 1f

    /** 1 is the settled red. Enter and exit fade this. */
    var opacity: Float = 1f

    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
        // Block-inlay width is added to the editor's preferred width. A wide
        // deleted line was opening a horizontal scrollbar and clipping real
        // lines. Paint uses the visible editor width instead.
        return InlayPaint.SCROLL_NEUTRAL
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
            val span = InlayPaint.visibleSpan(editor, targetRegion)
            canvas.color = ReviewColors.deletedBackground(editor)
            canvas.fillRect(targetRegion.x, targetRegion.y, span, targetRegion.height)
            canvas.color = ReviewColors.deletedGutter(editor)
            val bar = JBUI.scale(ReviewTheme.GUTTER_PX).coerceAtLeast(2)
            canvas.fillRoundRect(targetRegion.x, targetRegion.y, bar, targetRegion.height, bar, bar)
            canvas.font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
            // Normal editor text on the red fill. textAttributes is ignored on
            // purpose: a strikeout effect from the caret line must not cross the deleted text.
            canvas.color = ReviewColors.deletedForeground(editor)
            val metrics = canvas.fontMetrics
            val lineHeight = editor.lineHeight.coerceAtLeast(16)
            val leftPad = JBUI.scale(12)
            val textWidth = InlayPaint.textLimit(span, leftPad)
            var baseline = targetRegion.y + metrics.ascent + ((lineHeight - metrics.height) / 2).coerceAtLeast(0)
            var consumed = 0
            for (line in lines) {
                if (baseline > targetRegion.y + targetRegion.height) {
                    break
                }
                val fitted = InlayPaint.fit(metrics, line, textWidth)
                paintEmphasis(canvas, metrics, targetRegion.x + leftPad, baseline, line, consumed)
                canvas.color = ReviewColors.deletedForeground(editor)
                canvas.drawString(fitted, targetRegion.x + leftPad, baseline)
                consumed += line.length + 1
                baseline += lineHeight
            }
        } finally {
            canvas.dispose()
        }
    }

    private fun paintEmphasis(
        canvas: Graphics2D,
        metrics: FontMetrics,
        x: Int,
        baseline: Int,
        line: String,
        lineStart: Int,
    ) {
        if (emphasis.isEmpty() || line.isEmpty()) {
            return
        }
        val lineEnd = lineStart + line.length
        canvas.color = Motion.withAlpha(ReviewColors.kindDeleted, 0.28f)
        for ((start, end) in emphasis) {
            val localStart = start.coerceAtLeast(lineStart) - lineStart
            val localEnd = end.coerceAtMost(lineEnd) - lineStart
            if (localEnd <= localStart || localStart >= line.length) {
                continue
            }
            val prefix = line.substring(0, localStart.coerceAtMost(line.length))
            val slice = line.substring(localStart, localEnd.coerceAtMost(line.length))
            val left = x + metrics.stringWidth(prefix)
            val width = metrics.stringWidth(slice).coerceAtLeast(1)
            val top = baseline - metrics.ascent
            canvas.fillRect(left, top, width, metrics.height)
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

    /**
     * Full pills for the hunk under the caret or pointer. Other hunks paint a
     * one-line summary. Hit testing via [controlAt] stays available either way
     * so keymap tests do not depend on focus.
     */
    var expanded: Boolean = true

    /** Current-document offsets this hunk covers. A deletion has start == end. */
    var anchorStart: Int = 0
    var anchorEnd: Int = 0

    fun covers(editor: Editor, offset: Int): Boolean {
        val length = editor.document.textLength
        val safe = offset.coerceIn(0, length)
        if (anchorEnd > anchorStart) {
            return safe in anchorStart until anchorEnd
        }
        if (length == 0) {
            return true
        }
        val document = editor.document
        return document.getLineNumber(safe) == document.getLineNumber(anchorStart.coerceIn(0, length))
    }

    fun layout(editor: Editor): List<ControlBox> {
        val metrics = metrics(editor)
        var x = JBUI.scale(4)
        val boxes = ArrayList<ControlBox>(LABELS.size)
        val pad = JBUI.scale(10)
        for ((control, label) in LABELS) {
            val shown = if (control == HunkControl.ACCEPT) acceptLabel() else label
            val width = maxOf(JBUI.scale(52), metrics.stringWidth(shown) + pad * 2)
            boxes.add(ControlBox(control, x, width))
            x += width + JBUI.scale(GAP)
        }
        return boxes
    }

    /**
     * The pill stays the word Accept. The shortcut lives on the tooltip so a
     * narrow editor cannot cut the hint off mid-glyph.
     */
    private fun acceptLabel(): String = "Accept"

    /**
     * True when an overlay is painting this cluster on the overflow row.
     * The inlay then draws nothing, so the two copies do not stack.
     */
    var paintedByOverlay: Boolean = false

    /**
     * True when the cluster fits after the code. When false the pills move to
     * the block row under the hunk and this inlay stays a single pixel wide.
     */
    var inline: Boolean = true

    /** Kept at 0. Pills are never shifted back over the glyphs. */
    var paintShift: Int = 0

    /**
     * The editor clamped the after-line-end inlay back onto the glyphs.
     * Stay on the overflow row until the viewport has real spare room.
     */
    var forceOverflow: Boolean = false

    fun controlAt(editor: Editor, relativeX: Int): HunkControl? {
        return layout(editor).firstOrNull { relativeX >= it.x && relativeX < it.x + it.width }?.control
    }

    fun tooltip(control: HunkControl): String {
        val label = when (control) {
            HunkControl.ACCEPT -> "Accept"
            HunkControl.REJECT -> "Reject"
            HunkControl.DIFF -> "Show diff"
        }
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
        if (!expanded || !inline) {
            return InlayPaint.SCROLL_NEUTRAL
        }
        val editor = inlay.editor
        val width = ClusterPlacement.clusterWidth(layout(editor))
        val lineX = editor.visualPositionToXY(
            editor.offsetToVisualPosition(inlay.offset, true, false),
        ).x
        if (!ClusterPlacement.fits(lineX, width, ClusterPlacement.usableRight(editor))) {
            return InlayPaint.SCROLL_NEUTRAL
        }
        return width
    }

    override fun calcHeightInPixels(inlay: Inlay<*>): Int {
        return inlay.editor.lineHeight.coerceAtLeast(1)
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
            val pillHeight = JBUI.scale(22).coerceAtMost(targetRegion.height - JBUI.scale(4)).coerceAtLeast(1)
            val y = targetRegion.y + (targetRegion.height - pillHeight) / 2
            paintShift = 0
            if (!expanded || !inline || reveal < 0.04f || paintedByOverlay) {
                return
            }
            val caretX = editor.visualPositionToXY(
                editor.offsetToVisualPosition(inlay.offset, true, false),
            ).x
            val boxes = layout(editor)
            val clusterWidth = ClusterPlacement.clusterWidth(boxes)
            val usableRight = ClusterPlacement.usableRight(editor)
            val spills = targetRegion.x < caretX - 1 ||
                (usableRight > 0 && !ClusterPlacement.fits(targetRegion.x, clusterWidth, usableRight))
            if (spills) {
                if (!forceOverflow) {
                    forceOverflow = true
                    val host = editor
                    SwingUtilities.invokeLater { HunkClusterHost.reflow(host) }
                }
                return
            }
            val now = System.currentTimeMillis()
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
                val shown = if (control == HunkControl.ACCEPT) acceptLabel() else label
                val textX = x + (box.width - metrics.stringWidth(shown)) / 2
                val textY = y + (pillHeight - metrics.height) / 2 + metrics.ascent
                canvas.drawString(shown, textX, textY)
            }
        } finally {
            canvas.dispose()
        }
    }

    private fun metrics(editor: Editor): FontMetrics {
        return editor.contentComponent.getFontMetrics(buttonFont(editor))
    }

    companion object {
        internal const val GAP: Int = 6
        val HAND: Cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        val LABELS: List<Pair<HunkControl, String>> = listOf(
            HunkControl.ACCEPT to "Accept",
            HunkControl.REJECT to "Reject",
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

/**
 * Block inlays report a neutral width so they do not widen the editor.
 * Painting still covers the visible content component.
 */
/**
 * 3px rounded gutter bar. Deletions add a small wedge above the bar.
 * [scale] shrinks the bar toward the vertical center while a hunk resolves.
 */
internal class GutterMark(
    private val color: java.awt.Color,
    private val wedge: Boolean,
) : com.intellij.openapi.editor.markup.LineMarkerRenderer {
    var scale: Float = 1f

    override fun paint(editor: Editor, graphics: Graphics, rectangle: Rectangle) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val amount = scale.coerceIn(0.05f, 1f)
            val full = rectangle.height.coerceAtLeast(1)
            val height = (full * amount).toInt().coerceAtLeast(1)
            val y = rectangle.y + (full - height) / 2
            val bar = JBUI.scale(ReviewTheme.GUTTER_PX).coerceAtMost(rectangle.width.coerceAtLeast(1)).coerceAtLeast(2)
            canvas.color = color
            canvas.fillRoundRect(rectangle.x, y, bar, height, bar, bar)
            if (wedge) {
                val tip = JBUI.scale(7).coerceAtMost(rectangle.width)
                val xs = intArrayOf(rectangle.x, rectangle.x + tip, rectangle.x)
                val ys = intArrayOf(y, y, y + tip.coerceAtMost(height))
                canvas.fillPolygon(xs, ys, 3)
            }
        } finally {
            canvas.dispose()
        }
    }
}

/**
 * Whether the Accept / Reject cluster can sit after the code.
 *
 * [naturalX] is the left of the cluster in editor content coordinates. The
 * cluster stays inline only when its full width (both pills and the gaps)
 * ends before [visibleRight]. [visibleRight] is the paintable edge: the
 * scrolling visible area minus the vertical scrollbar and the gutter. A zero
 * [visibleRight] means the editor has no viewport yet (headless tests), so
 * the cluster stays inline. It is never moved left onto the text; the caller
 * puts an overflow cluster on the block row under the hunk.
 */
internal object ClusterPlacement {
    fun fits(naturalX: Int, clusterWidth: Int, visibleRight: Int, pad: Int = JBUI.scale(8)): Boolean {
        // Exactly zero means the editor has no viewport yet (headless tests).
        // A negative edge is a real viewport that the scrollbar and gutter ate.
        if (visibleRight == 0) {
            return true
        }
        if (visibleRight < 0) {
            return false
        }
        return naturalX + clusterWidth <= visibleRight - pad
    }

    /** Right edge of the paintable content. A zero area width stays zero. */
    fun usableRight(areaX: Int, areaWidth: Int, scrollbarWidth: Int, gutterWidth: Int): Int {
        if (areaWidth <= 0) {
            return 0
        }
        return areaX + areaWidth - scrollbarWidth.coerceAtLeast(0) - gutterWidth.coerceAtLeast(0)
    }

    fun usableRight(editor: Editor): Int {
        val area = editor.scrollingModel.visibleArea
        val ex = editor as? EditorEx
        val bar = ex?.scrollPane?.verticalScrollBar
        val scrollbar = if (bar != null && bar.isVisible) bar.width else 0
        val gutter = ex?.gutterComponentEx?.width ?: 0
        return usableRight(area.x, area.width, scrollbar, gutter)
    }

    /** Leading gap, both pills, the gap between them, and the trailing gap. */
    fun clusterWidth(boxes: List<ControlBox>, trailingGap: Int = JBUI.scale(ReviewControlsRenderer.GAP)): Int {
        val last = boxes.lastOrNull() ?: return 0
        return last.x + last.width + trailingGap
    }
}

/**
 * Empty block row under a hunk whose line-end cluster does not fit.
 *
 * Accept and Reject are painted on this row, right-aligned inside the visible
 * editor, so both pills stay on screen. Width stays neutral so the editor
 * does not grow a horizontal scrollbar.
 */
internal class OverflowControlsRow(
    private val renderer: ReviewControlsRenderer,
) : EditorCustomElementRenderer {
    override fun calcWidthInPixels(inlay: Inlay<*>): Int = InlayPaint.SCROLL_NEUTRAL

    override fun calcHeightInPixels(inlay: Inlay<*>): Int {
        return inlay.editor.lineHeight.coerceAtLeast(JBUI.scale(22))
    }

    /** Left edge of the cluster inside [region], in the same coordinates. */
    fun clusterOrigin(editor: Editor, region: Rectangle): Int {
        val boxes = renderer.layout(editor)
        val painted = boxes.lastOrNull()?.let { it.x + it.width } ?: return region.x
        val pad = JBUI.scale(8)
        val span = InlayPaint.visibleSpan(editor, region)
        val bar = (editor as? EditorEx)?.scrollPane?.verticalScrollBar
        val scrollbar = if (bar != null && bar.isVisible) bar.width else 0
        val right = region.x + span - scrollbar.coerceAtLeast(0)
        return (right - pad - painted).coerceAtLeast(region.x + pad)
    }

    override fun paint(inlay: Inlay<*>, graphics: Graphics, targetRegion: Rectangle, textAttributes: TextAttributes) {
        if (!renderer.expanded || renderer.reveal < 0.04f) {
            return
        }
        val editor = inlay.editor
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val shown = renderer.reveal.coerceIn(0f, 1f)
            if (shown < 0.999f) {
                canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, shown)
            }
            canvas.font = ReviewControlsRenderer.buttonFont(editor)
            val metrics = canvas.fontMetrics
            val boxes = renderer.layout(editor)
            val pillHeight = JBUI.scale(22).coerceAtMost(targetRegion.height - JBUI.scale(2)).coerceAtLeast(1)
            val y = targetRegion.y + (targetRegion.height - pillHeight) / 2
            val origin = clusterOrigin(editor, targetRegion)
            val arc = pillHeight
            val now = System.currentTimeMillis()
            for ((control, label) in ReviewControlsRenderer.LABELS) {
                val box = boxes.first { it.control == control }
                val hoverAmount = renderer.hover.amount(control, now)
                val pressed = renderer.hover.isPressed(control)
                val x = origin + box.x
                canvas.color = ReviewColors.pillFill(control, hoverAmount, pressed)
                canvas.fillRoundRect(x, y, box.width, pillHeight, arc, arc)
                canvas.color = ReviewColors.pillBorder
                canvas.drawRoundRect(x, y, box.width - 1, pillHeight - 1, arc, arc)
                canvas.color = ReviewColors.pillText(control, hoverAmount)
                val textX = x + (box.width - metrics.stringWidth(label)) / 2
                val textY = y + (pillHeight - metrics.height) / 2 + metrics.ascent
                canvas.drawString(label, textX, textY)
            }
        } finally {
            canvas.dispose()
        }
    }
}

internal object InlayPaint {
    const val SCROLL_NEUTRAL: Int = 1

    fun span(editor: Editor, target: Rectangle): Int {
        return visibleSpan(editor, target)
    }

    /**
     * Width from the inlay's left edge to the visible editor's right edge.
     *
     * The content component can be only as wide as the current text. Deleted
     * lines are often longer, so the span follows the viewport, and the paint
     * stops on that edge instead of drawing under the next panel.
     */
    fun visibleSpan(editor: Editor, target: Rectangle): Int {
        val visible = editor.scrollingModel.visibleArea
        val component = (editor.contentComponent.width - target.x).coerceAtLeast(0)
        val visibleSpan = if (visible.width > 0) {
            (visible.x + visible.width - target.x).coerceAtLeast(0)
        } else {
            0
        }
        val edge = if (visibleSpan > 0) visibleSpan else component
        return maxOf(edge, target.width, 1)
    }

    /** Text width that ends on a padding boundary inside [span]. */
    fun textLimit(span: Int, leftPad: Int): Int {
        val endPad = JBUI.scale(8)
        return (span - leftPad - endPad).coerceAtLeast(8)
    }

    fun fit(metrics: FontMetrics, text: String, maxWidth: Int): String {
        if (maxWidth <= 0 || metrics.stringWidth(text) <= maxWidth) {
            return text
        }
        val ellipsis = "…"
        var end = text.length
        while (end > 0 && metrics.stringWidth(text.substring(0, end) + ellipsis) > maxWidth) {
            end = if (end > 1) text.offsetByCodePoints(end, -1) else 0
        }
        return if (end <= 0) ellipsis else text.substring(0, end) + ellipsis
    }
}
