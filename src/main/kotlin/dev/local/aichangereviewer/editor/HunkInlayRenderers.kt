package dev.local.aichangereviewer.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.local.aichangereviewer.actions.ReviewActionIds
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Cursor
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D

internal enum class HunkControl {
    PREVIOUS,
    NEXT,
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
            val deletedBg = ReviewColors.deletedBackground(editor)
            val deletedGutter = ReviewColors.deletedGutter(editor)
            canvas.color = deletedBg
            canvas.fillRect(targetRegion.x, targetRegion.y, span, targetRegion.height)
            canvas.color = deletedGutter
            val bar = JBUI.scale(ReviewTheme.GUTTER_PX).coerceAtLeast(2)
            canvas.fillRoundRect(targetRegion.x, targetRegion.y, bar, targetRegion.height, bar, bar)
            // Quiet hairline frame using fillRect so line-drawing assertions stay clean.
            if (targetRegion.height >= 4) {
                canvas.color = Motion.withAlpha(deletedGutter, 0.24f)
                canvas.fillRect(targetRegion.x + bar, targetRegion.y, (span - bar).coerceAtLeast(0), 1)
                canvas.fillRect(targetRegion.x + bar, targetRegion.y + targetRegion.height - 1, (span - bar).coerceAtLeast(0), 1)
            }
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
        canvas.color = Motion.withAlpha(ReviewColors.kindDeleted, 0.26f)
        val arc = JBUI.scale(3)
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
            canvas.fillRoundRect(left, top, width, metrics.height, arc, arc)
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
    }
}

internal data class ControlBox(
    val control: HunkControl,
    val x: Int,
    val width: Int,
)

/**
 * Compact segmented micro-toolbar painted above a pending hunk.
 *
 * Groups Previous/Next navigation and Accept/Reject actions inside one unified
 * JetBrains-style surface with crisp vector glyphs and quiet hairline dividers.
 * Clicks route through [ReviewOperations], the same path as keymap actions.
 */
internal class ReviewControlsRenderer(
    val path: String,
    val hunkId: String,
) : EditorCustomElementRenderer {
    val hover: HoverMixer = HoverMixer()

    /** Fades the toolbar in and out with the hunk. */
    var reveal: Float = 1f

    /** Every pending hunk stays expanded so caret movement never reflows layout. */
    var expanded: Boolean = true

    /** Caret or pointer is on this hunk. Painting only; width stays constant. */
    var emphasized: Boolean = false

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
        var x = JBUI.scale(8)
        val boxes = ArrayList<ControlBox>(LABELS.size)
        val iconSlot = JBUI.scale(12)
        val pad = JBUI.scale(8)
        for ((control, label) in LABELS) {
            val width = when (control) {
                HunkControl.PREVIOUS, HunkControl.NEXT -> JBUI.scale(24)
                else -> {
                    val shown = if (control == HunkControl.ACCEPT) acceptLabel() else label
                    maxOf(JBUI.scale(60), metrics.stringWidth(shown) + iconSlot + pad * 2)
                }
            }
            boxes.add(ControlBox(control, x, width))
            x += width + JBUI.scale(1)
        }
        return boxes
    }

    private fun acceptLabel(): String = "Accept"

    fun controlAt(editor: Editor, relativeX: Int): HunkControl? {
        return layout(editor).firstOrNull { relativeX >= it.x && relativeX < it.x + it.width }?.control
    }

    fun tooltip(control: HunkControl): String {
        val label = when (control) {
            HunkControl.PREVIOUS -> "Previous change"
            HunkControl.NEXT -> "Next change"
            HunkControl.ACCEPT -> "Accept"
            HunkControl.REJECT -> "Reject"
            HunkControl.DIFF -> "Show diff"
        }
        val shortcut = KeymapUtil.getFirstKeyboardShortcutText(actionId(control))
        return if (shortcut.isBlank()) label else "$label ($shortcut)"
    }

    fun perform(project: Project, control: HunkControl) {
        when (control) {
            HunkControl.PREVIOUS -> ReviewOperations.previous(project)
            HunkControl.NEXT -> ReviewOperations.next(project)
            HunkControl.ACCEPT -> ReviewOperations.acceptHunk(project, path, hunkId)
            HunkControl.REJECT -> ReviewOperations.rejectHunk(project, path, hunkId)
            HunkControl.DIFF -> ReviewOperations.showDiff(project, path)
        }
    }

    override fun calcWidthInPixels(inlay: Inlay<*>): Int {
        return ClusterPlacement.clusterWidth(layout(inlay.editor), trailingGap = JBUI.scale(8)).coerceAtLeast(1)
    }

    override fun calcHeightInPixels(inlay: Inlay<*>): Int {
        return JBUI.scale(28)
    }

    override fun paint(inlay: Inlay<*>, graphics: Graphics, targetRegion: Rectangle, textAttributes: TextAttributes) {
        val editor = inlay.editor
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            val shown = reveal.coerceIn(0f, 1f)
            if (shown < 0.999f) {
                canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, shown)
            }
            canvas.font = buttonFont(editor)
            if (reveal < 0.04f) {
                return
            }
            val barHeight = JBUI.scale(22).coerceAtMost(targetRegion.height - JBUI.scale(4)).coerceAtLeast(1)
            val y = targetRegion.y + (targetRegion.height - barHeight) / 2
            paintChips(editor, canvas, targetRegion.x, y, barHeight)
        } finally {
            canvas.dispose()
        }
    }

    fun paintChips(editor: Editor, canvas: Graphics2D, originX: Int, y: Int, pillHeight: Int) {
        val boxes = layout(editor)
        if (boxes.isEmpty()) {
            return
        }
        val first = boxes.first()
        val last = boxes.last()
        val barX = originX + first.x
        val barW = (last.x + last.width - first.x).coerceAtLeast(1)
        val radius = JBUI.scale(ReviewTheme.RADIUS_SM).toFloat().coerceAtMost(pillHeight / 2f)
        val outerShape = RoundRectangle2D.Float(barX.toFloat(), y.toFloat(), barW.toFloat(), pillHeight.toFloat(), radius * 2f, radius * 2f)

        val now = System.currentTimeMillis()
        val metrics = canvas.fontMetrics

        // Base surface for the unified micro-toolbar.
        canvas.color = ReviewColors.toolbarFill
        canvas.fill(outerShape)

        // Segment fills clipped to the rounded container so corners stay clean.
        val previousClip = canvas.clip
        canvas.clip(outerShape)
        for ((index, entry) in LABELS.withIndex()) {
            val (control, label) = entry
            val box = boxes[index]
            val hoverAmount = hover.amount(control, now)
            val pressed = hover.isPressed(control)
            val x = originX + box.x
            val segFill = ReviewColors.chipFill(control, hoverAmount, pressed)
            if (segFill.rgb != ReviewColors.toolbarFill.rgb || segFill.alpha != ReviewColors.toolbarFill.alpha) {
                canvas.color = segFill
                canvas.fillRect(x, y, box.width, pillHeight)
            }
            if (index > 0) {
                canvas.color = ReviewColors.toolbarDivider
                val dividerPad = if (control == HunkControl.ACCEPT || control == HunkControl.REJECT) 0 else JBUI.scale(4)
                canvas.fillRect(x - JBUI.scale(1), y + dividerPad, JBUI.scale(1), (pillHeight - dividerPad * 2).coerceAtLeast(1))
            }
            val fg = ReviewColors.chipText(control, hoverAmount)
            canvas.color = fg
            when (control) {
                HunkControl.PREVIOUS -> paintChevronIcon(canvas, x + box.width / 2f, y + pillHeight / 2f, up = true)
                HunkControl.NEXT -> paintChevronIcon(canvas, x + box.width / 2f, y + pillHeight / 2f, up = false)
                else -> {
                    val shown = if (control == HunkControl.ACCEPT) acceptLabel() else label
                    val iconW = JBUI.scale(9)
                    val iconGap = JBUI.scale(4)
                    val contentW = iconW + iconGap + metrics.stringWidth(shown)
                    val startX = x + (box.width - contentW) / 2
                    val midY = y + pillHeight / 2f
                    if (control == HunkControl.ACCEPT) {
                        paintCheckIcon(canvas, startX + iconW / 2f, midY)
                    } else {
                        paintCrossIcon(canvas, startX + iconW / 2f, midY)
                    }
                    val textY = y + (pillHeight - metrics.height) / 2 + metrics.ascent
                    canvas.drawString(shown, startX + iconW + iconGap, textY)
                }
            }
        }
        canvas.clip = previousClip

        // Crisp 1px outer hairline border; subtle accent tint when focused.
        canvas.stroke = BasicStroke(1f)
        canvas.color = if (emphasized) ReviewColors.toolbarBorderActive else ReviewColors.toolbarBorder
        canvas.draw(
            RoundRectangle2D.Float(
                barX + 0.5f,
                y + 0.5f,
                (barW - 1f).coerceAtLeast(1f),
                (pillHeight - 1f).coerceAtLeast(1f),
                radius * 2f,
                radius * 2f,
            ),
        )
    }

    private fun paintChevronIcon(canvas: Graphics2D, cx: Float, cy: Float, up: Boolean) {
        val halfW = JBUIScale.scale(3.2f)
        val halfH = JBUIScale.scale(1.8f)
        val path = Path2D.Float()
        if (up) {
            path.moveTo(cx - halfW, cy + halfH)
            path.lineTo(cx, cy - halfH)
            path.lineTo(cx + halfW, cy + halfH)
        } else {
            path.moveTo(cx - halfW, cy - halfH)
            path.lineTo(cx, cy + halfH)
            path.lineTo(cx + halfW, cy - halfH)
        }
        canvas.stroke = BasicStroke(1.35f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        canvas.draw(path)
    }

    private fun paintCheckIcon(canvas: Graphics2D, cx: Float, cy: Float) {
        val path = Path2D.Float()
        path.moveTo(cx - JBUIScale.scale(3.4f), cy + JBUIScale.scale(0.2f))
        path.lineTo(cx - JBUIScale.scale(1.0f), cy + JBUIScale.scale(2.6f))
        path.lineTo(cx + JBUIScale.scale(3.6f), cy - JBUIScale.scale(2.4f))
        canvas.stroke = BasicStroke(1.45f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        canvas.draw(path)
    }

    private fun paintCrossIcon(canvas: Graphics2D, cx: Float, cy: Float) {
        val arm = JBUIScale.scale(2.6f)
        val path = Path2D.Float()
        path.moveTo(cx - arm, cy - arm)
        path.lineTo(cx + arm, cy + arm)
        path.moveTo(cx + arm, cy - arm)
        path.lineTo(cx - arm, cy + arm)
        canvas.stroke = BasicStroke(1.35f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        canvas.draw(path)
    }

    private fun metrics(editor: Editor): FontMetrics {
        return editor.contentComponent.getFontMetrics(buttonFont(editor))
    }

    companion object {
        internal const val GAP: Int = 1
        internal const val CHIP_ARC: Int = 6
        val HAND: Cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        val LABELS: List<Pair<HunkControl, String>> = listOf(
            HunkControl.PREVIOUS to "\u2191",
            HunkControl.NEXT to "\u2193",
            HunkControl.ACCEPT to "Accept",
            HunkControl.REJECT to "Reject",
        )

        fun buttonFont(editor: Editor): Font {
            val size = (editor.colorsScheme.editorFontSize - 1).toFloat().coerceIn(11f, 12.5f)
            return UIUtil.getLabelFont().deriveFont(Font.PLAIN, size)
        }

        fun actionId(control: HunkControl): String {
            return when (control) {
                HunkControl.PREVIOUS -> ReviewActionIds.PREVIOUS_CHANGE
                HunkControl.NEXT -> ReviewActionIds.NEXT_CHANGE
                HunkControl.ACCEPT -> ReviewActionIds.ACCEPT_CHANGE_AT_CARET
                HunkControl.REJECT -> ReviewActionIds.REJECT_CHANGE_AT_CARET
                HunkControl.DIFF -> ReviewActionIds.SHOW_DIFF_AT_CARET
            }
        }
    }
}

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

/** Geometry helpers for inline hunk toolbars and viewport width calculations. */
internal object ClusterPlacement {
    fun fits(naturalX: Int, clusterWidth: Int, visibleRight: Int, pad: Int = JBUI.scale(8)): Boolean {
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

    /** Leading inset, all control boxes, and trailing gap. */
    fun clusterWidth(boxes: List<ControlBox>, trailingGap: Int = JBUI.scale(ReviewControlsRenderer.GAP)): Int {
        val last = boxes.lastOrNull() ?: return 0
        return last.x + last.width + trailingGap
    }
}

internal object InlayPaint {
    const val SCROLL_NEUTRAL: Int = 1

    fun span(editor: Editor, target: Rectangle): Int {
        return visibleSpan(editor, target)
    }

    /**
     * Width from the inlay's left edge to the visible editor's right edge.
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
