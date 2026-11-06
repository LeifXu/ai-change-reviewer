package dev.local.aichangereviewer.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.ex.RangeHighlighterEx
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Disposer
import dev.local.aichangereviewer.session.FileChange
import dev.local.aichangereviewer.session.HunkKind
import dev.local.aichangereviewer.session.ReviewHunk
import java.awt.Color
import javax.swing.Timer
import kotlin.math.max
import kotlin.math.min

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
    private val slots = ArrayList<MotionSlot>()
    private val timer = Timer(Motion.FRAME_MS) { tick(System.currentTimeMillis()) }
    private var pointerRenderer: ReviewControlsRenderer? = null
    private var hoverOffset: Int? = null
    private var cluster: HunkClusterOverlay? = null
    private var overflowInlay: Inlay<*>? = null
    private var overflowRenderer: ReviewControlsRenderer? = null
    private val caretListener = object : CaretListener {
        override fun caretPositionChanged(event: CaretEvent) {
            updateFocus()
        }
    }

    init {
        timer.isRepeats = true
        editor.caretModel.addCaretListener(caretListener, this)
    }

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
        if (!MotionGate.active(editor.project)) {
            timer.stop()
            clearMarkers()
            placeAll(change, animate = false)
            return
        }
        reconcile(change)
    }

    fun pulse(hunkId: String) {
        if (disposed || !MotionGate.active(editor.project)) {
            return
        }
        val now = System.currentTimeMillis()
        var kicked = false
        for (slot in slots) {
            if (slot.hunkId == hunkId && (slot.role == EditorReviewKeys.GREEN || slot.role == EditorReviewKeys.DELETED)) {
                slot.motion.pulse(now)
                kicked = true
            }
        }
        if (kicked) {
            kick()
        }
    }

    fun controlUnder(point: java.awt.Point): LocatedControl? {
        if (disposed || editor.isDisposed) {
            return null
        }
        val row = overflowInlay
        val rowRenderer = overflowRenderer
        if (row != null && row.isValid && rowRenderer != null && rowRenderer.expanded) {
            val bounds = row.bounds
            val painter = row.renderer as? OverflowControlsRow
            if (bounds != null && painter != null &&
                point.y >= bounds.y && point.y < bounds.y + bounds.height
            ) {
                val relative = point.x - painter.clusterOrigin(editor, bounds)
                if (rowRenderer.controlAt(editor, relative) != null) {
                    return LocatedControl(rowRenderer, relative)
                }
            }
        }
        for (inlay in inlays) {
            if (!inlay.isValid) {
                continue
            }
            val renderer = inlay.renderer as? ReviewControlsRenderer ?: continue
            if (renderer.paintedByOverlay) {
                continue
            }
            val bounds = inlay.bounds ?: continue
            val left = bounds.x + renderer.paintShift
            val width = renderer.calcWidthInPixels(inlay).coerceAtLeast(bounds.width)
            if (point.y >= bounds.y && point.y < bounds.y + bounds.height && point.x >= left && point.x < left + width) {
                return LocatedControl(renderer, point.x - left)
            }
        }
        return null
    }

    fun notePointer(renderer: ReviewControlsRenderer?) {
        if (pointerRenderer === renderer) {
            return
        }
        pointerRenderer = renderer
        updateFocus()
    }

    fun focusAt(offset: Int?) {
        hoverOffset = offset
        updateFocus()
    }

    fun updateFocus() {
        if (disposed || editor.isDisposed) {
            return
        }
        val offset = editor.caretModel.offset
        val pointed = hoverOffset
        for (mark in controlMarks) {
            val focused = mark.renderer === pointerRenderer ||
                mark.renderer.covers(editor, offset) ||
                (pointed != null && mark.renderer.covers(editor, pointed))
            if (!mark.renderer.expanded) {
                mark.renderer.expanded = true
                inlays.firstOrNull { it.renderer === mark.renderer && it.isValid }?.update()
            }
            if (mark.renderer.emphasized != focused) {
                mark.renderer.emphasized = focused
                repaintControls(mark.renderer)
            }
        }
        syncCluster()
    }

    fun repaintCluster(renderer: ReviewControlsRenderer) {
        cluster?.repaint()
        overflowInlay?.repaint()
        repaintControls(renderer)
    }

    /**
     * Shows or hides the empty block row that hosts Accept / Reject when the
     * pills do not fit after the code. The row is not part of [inlays] so a
     * width refresh of the line-end inlay does not dispose it.
     */
    fun showOverflow(renderer: ReviewControlsRenderer?) {
        if (disposed || editor.isDisposed || renderer == null || !renderer.expanded) {
            clearOverflow()
            return
        }
        val mark = controlMarks.find { it.renderer === renderer } ?: run {
            clearOverflow()
            return
        }
        val existing = overflowInlay
        if (overflowRenderer === renderer && existing != null && existing.isValid && existing.offset == mark.offset) {
            return
        }
        clearOverflow()
        val inlay = editor.inlayModel.addBlockElement(
            mark.offset.coerceIn(0, editor.document.textLength),
            true,
            false,
            0,
            OverflowControlsRow(renderer),
        ) ?: return
        inlay.putUserData(EditorReviewKeys.HUNK_ID, renderer.hunkId)
        inlay.putUserData(EditorReviewKeys.ROLE, EditorReviewKeys.CONTROLS)
        overflowInlay = inlay
        overflowRenderer = renderer
    }

    fun controlInlayBounds(renderer: ReviewControlsRenderer): java.awt.Rectangle? {
        val inlay = inlays.firstOrNull { it.renderer === renderer && it.isValid } ?: return null
        val bounds = inlay.bounds ?: return null
        if (bounds.width <= 0 || bounds.height <= 0) {
            return null
        }
        return bounds
    }

    fun overflowBounds(): java.awt.Rectangle? {
        val inlay = overflowInlay ?: return null
        if (!inlay.isValid) {
            return null
        }
        return inlay.bounds
    }

    fun refreshControlWidth(renderer: ReviewControlsRenderer) {
        if (editor.isDisposed) {
            return
        }
        val inlay = inlays.firstOrNull { it.renderer === renderer && it.isValid } ?: return
        inlay.update()
    }

    private fun clearOverflow() {
        val inlay = overflowInlay
        overflowInlay = null
        overflowRenderer = null
        if (inlay != null && inlay.isValid && !editor.isDisposed) {
            Disposer.dispose(inlay)
        }
    }

    fun hover(active: ReviewControlsRenderer?, control: HunkControl?) {
        val now = System.currentTimeMillis()
        var changed = false
        for (mark in controlMarks) {
            val next = if (mark.renderer === active) control else null
            if (mark.renderer.hover.setHover(next, now)) {
                changed = true
            }
        }
        if (changed || controlMarks.any { it.renderer.hover.moving(now) }) {
            repaintControls(active)
            cluster?.repaint()
            overflowInlay?.repaint()
            kick()
        }
    }

    fun press(active: ReviewControlsRenderer, control: HunkControl) {
        active.hover.press(control)
        repaintControls(active)
    }

    override fun dispose() {
        timer.stop()
        if (disposed) {
            return
        }
        disposed = true
        clearOverflow()
        cluster?.let { HunkClusterHost.detach(editor, it) }
        cluster = null
        if (!editor.isDisposed) {
            clearMarkers()
        } else {
            greenMarks.clear()
            deletedMarks.clear()
            controlMarks.clear()
            highlighters.clear()
            inlays.clear()
            slots.clear()
        }
    }

    private fun placeAll(change: FileChange, animate: Boolean) {
        val document = editor.document
        for (hunk in change.hunks) {
            if (!fits(document.textLength, document.charsSequence, hunk)) {
                continue
            }
            placeHunk(change.path, hunk, animate)
        }
        if (animate) {
            kick()
        }
        updateFocus()
    }

    private fun placeHunk(path: String, hunk: ReviewHunk, animate: Boolean) {
        if (hunk.kind != HunkKind.DELETED && hunk.endLine2 > hunk.startLine2) {
            addGreen(hunk, animate)
            addWords(hunk)
        }
        if (hunk.kind == HunkKind.DELETED) {
            addGutter(hunk, ReviewColors.gutterFor(editor, hunk.kind), "Deleted", wedge = true)
        }
        if (hunk.kind != HunkKind.ADDED) {
            val lines = DeletedLinesRenderer.visualLines(hunk.baselineText)
            if (lines.isNotEmpty()) {
                addDeleted(hunk, animate)
            }
        }
        addControls(path, hunk, animate)
    }

    private fun reconcile(change: FileChange) {
        val now = System.currentTimeMillis()
        val document = editor.document
        val desired = change.hunks.filter { fits(document.textLength, document.charsSequence, it) }
        val desiredIds = desired.map { it.id }.toSet()
        val known = HashSet<String>()
        greenMarks.mapTo(known) { it.hunkId }
        deletedMarks.mapTo(known) { it.hunkId }
        controlMarks.mapTo(known) { it.hunkId }
        for (id in known) {
            if (id !in desiredIds) {
                startExit(id, now)
            }
        }
        for (hunk in desired) {
            syncGreen(hunk)
            syncDeleted(hunk)
            syncControls(change.path, hunk)
            syncGutter(hunk)
        }
        kick()
        updateFocus()
    }

    private fun addGreen(hunk: ReviewHunk, animate: Boolean = false) {
        val range = changedLineOffsets(hunk) ?: return
        val attributes = TextAttributes()
        val base = ReviewColors.lineTint(editor, hunk.kind)
        attributes.backgroundColor = base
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
        // A line highlighter also paints one character after the glyphs, and the
        // scrollbar mark uses the error-stripe color. The scheme stripe is a
        // saturated green block at the end of a long line. Keep both the same
        // soft tint as the line, and draw the scrollbar mark as a hairline.
        suppressEndCap(highlighter)
        highlighter.setErrorStripeMarkColor(base)
        highlighter.setThinErrorStripeMark(true)
        highlighter.errorStripeTooltip = if (hunk.kind == HunkKind.MODIFIED) "Modified" else "Added"
        val gutter = ReviewColors.gutterFor(editor, hunk.kind)
        highlighter.lineMarkerRenderer = GutterMark(gutter, wedge = false)
        highlighters.add(highlighter)
        greenMarks.add(GreenMark(hunk.id, highlighter.startOffset, highlighter.endOffset))
        if (animate) {
            val motion = HighlightMotion()
            motion.start(System.currentTimeMillis())
            attributes.backgroundColor = Motion.withAlpha(base, 0f)
            slots.add(
                MotionSlot(
                    role = EditorReviewKeys.GREEN,
                    hunkId = hunk.id,
                    motion = motion,
                    highlighter = highlighter,
                    attributes = attributes,
                    base = base,
                ),
            )
        }
    }

    /**
     * Stops the one-character cap the painter draws after a line highlighter.
     *
     * [RangeHighlighterEx.setAfterEndOfLine] is unimplemented on the frontend
     * highlighter wrapper and throws. The wrapper's origin is the real mark,
     * so the flag is cleared there when the cast target cannot store it.
     */
    private fun suppressEndCap(highlighter: RangeHighlighter) {
        val exposed = highlighter as? RangeHighlighterEx ?: return
        if (!runCatching { exposed.isAfterEndOfLine = false }.isSuccess) {
            val origin = runCatching {
                exposed.javaClass.methods
                    .firstOrNull { it.name == "origin" && it.parameterCount == 0 }
                    ?.invoke(exposed) as? RangeHighlighterEx
            }.getOrNull()
            if (origin != null && origin !== exposed) {
                runCatching { origin.isAfterEndOfLine = false }
            }
        }
    }

    private fun addGutter(hunk: ReviewHunk, color: java.awt.Color, tooltip: String, wedge: Boolean) {
        val line = lineOf(hunk.startOffset2) ?: return
        val highlighter = editor.markupModel.addLineHighlighter(
            line,
            HighlighterLayer.ADDITIONAL_SYNTAX,
            TextAttributes(),
        )
        highlighter.putUserData(EditorReviewKeys.HUNK_ID, hunk.id)
        highlighter.putUserData(EditorReviewKeys.ROLE, EditorReviewKeys.GUTTER)
        highlighter.setErrorStripeMarkColor(color)
        highlighter.setThinErrorStripeMark(true)
        highlighter.errorStripeTooltip = tooltip
        highlighter.lineMarkerRenderer = GutterMark(color, wedge)
        highlighters.add(highlighter)
    }

    private fun addWords(hunk: ReviewHunk) {
        if (hunk.kind != HunkKind.MODIFIED) {
            return
        }
        val document = editor.document
        val beforeLines = DeletedLinesRenderer.visualLines(hunk.baselineText)
        val afterLines = DeletedLinesRenderer.visualLines(hunk.currentText)
        val count = minOf(beforeLines.size, afterLines.size, 40)
        val tint = ReviewColors.wordTint(editor, hunk.kind)
        for (index in 0 until count) {
            val line = hunk.startLine2 + index
            if (line !in 0 until document.lineCount) {
                break
            }
            val start = document.getLineStartOffset(line)
            for ((wordStart, wordEnd) in WordSpans.inAfter(beforeLines[index], afterLines[index])) {
                val from = (start + wordStart).coerceIn(0, document.textLength)
                val to = (start + wordEnd).coerceIn(from, document.textLength)
                if (to <= from) {
                    continue
                }
                val attributes = TextAttributes()
                attributes.backgroundColor = tint
                val highlighter = editor.markupModel.addRangeHighlighter(
                    from,
                    to,
                    HighlighterLayer.ADDITIONAL_SYNTAX + 1,
                    attributes,
                    HighlighterTargetArea.EXACT_RANGE,
                )
                highlighter.putUserData(EditorReviewKeys.HUNK_ID, hunk.id)
                highlighter.putUserData(EditorReviewKeys.ROLE, EditorReviewKeys.WORD)
                suppressEndCap(highlighter)
                highlighters.add(highlighter)
            }
        }
    }

    private fun addDeleted(hunk: ReviewHunk, animate: Boolean = false) {
        val offset = hunk.startOffset2.coerceIn(0, editor.document.textLength)
        val currentLines = DeletedLinesRenderer.visualLines(hunk.currentText)
        val baseLines = DeletedLinesRenderer.visualLines(hunk.baselineText)
        val emphasis = ArrayList<Pair<Int, Int>>()
        var cursor = 0
        for (index in baseLines.indices) {
            val line = baseLines[index]
            val other = currentLines.getOrNull(index).orEmpty()
            for ((start, end) in WordSpans.inBefore(line, other)) {
                emphasis.add(cursor + start to cursor + end)
            }
            cursor += line.length + 1
        }
        val renderer = DeletedLinesRenderer(hunk.baselineText, emphasis)
        if (animate) {
            renderer.opacity = 0f
        }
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
        if (animate) {
            val motion = HighlightMotion()
            motion.start(System.currentTimeMillis())
            slots.add(
                MotionSlot(
                    role = EditorReviewKeys.DELETED,
                    hunkId = hunk.id,
                    motion = motion,
                    inlay = inlay,
                ),
            )
        }
    }

    private fun addControls(path: String, hunk: ReviewHunk, animate: Boolean = false) {
        val offset = controlOffset(hunk)
        val renderer = ReviewControlsRenderer(path = path, hunkId = hunk.id)
        rememberRange(renderer, hunk)
        if (animate) {
            renderer.reveal = 0f
        }
        val inlay = editor.inlayModel.addAfterLineEndElement(
            offset,
            com.intellij.openapi.editor.InlayProperties()
                .relatesToPrecedingText(true)
                .priority(CONTROLS_PRIORITY),
            renderer,
        ) ?: return
        inlay.putUserData(EditorReviewKeys.HUNK_ID, hunk.id)
        inlay.putUserData(EditorReviewKeys.ROLE, EditorReviewKeys.CONTROLS)
        inlays.add(inlay)
        controlMarks.add(ControlMark(hunk.id, offset, renderer))
        if (animate) {
            val motion = HighlightMotion()
            motion.start(System.currentTimeMillis())
            slots.add(
                MotionSlot(
                    role = EditorReviewKeys.CONTROLS,
                    hunkId = hunk.id,
                    motion = motion,
                    inlay = inlay,
                ),
            )
        }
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
    private fun rememberRange(renderer: ReviewControlsRenderer, hunk: ReviewHunk) {
        val length = editor.document.textLength
        renderer.anchorStart = hunk.startOffset2.coerceIn(0, length)
        renderer.anchorEnd = hunk.endOffset2.coerceIn(0, length)
    }

    /**
     * End of the hunk's first current line. An after-line-end inlay anchored
     * here sits on that line and does not add a row.
     */
    private fun controlOffset(hunk: ReviewHunk): Int {
        val document = editor.document
        val length = document.textLength
        if (document.lineCount == 0) {
            return 0
        }
        val line = if (hunk.kind == HunkKind.DELETED || hunk.endLine2 <= hunk.startLine2) {
            lineOf(hunk.startOffset2) ?: 0
        } else {
            hunk.startLine2
        }
        return document.getLineEndOffset(line.coerceIn(0, document.lineCount - 1))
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
        slots.clear()
        clearOverflow()
        cluster?.follow(null)
    }

    private fun syncGreen(hunk: ReviewHunk) {
        val want = hunk.kind != HunkKind.DELETED && hunk.endLine2 > hunk.startLine2
        val range = if (want) changedLineOffsets(hunk) else null
        val existing = if (isLeaving(hunk.id, EditorReviewKeys.GREEN)) null else greenMarks.find { it.hunkId == hunk.id }
        if (!want || range == null) {
            if (existing != null) {
                removeRole(hunk.id, EditorReviewKeys.GREEN)
            }
            return
        }
        if (existing != null && existing.start == range.first && existing.end == range.second) {
            return
        }
        if (existing != null) {
            removeRole(hunk.id, EditorReviewKeys.GREEN)
            removeRole(hunk.id, EditorReviewKeys.WORD)
        }
        addGreen(hunk, animate = true)
        addWords(hunk)
    }

    private fun syncDeleted(hunk: ReviewHunk) {
        val lines = if (hunk.kind == HunkKind.ADDED) emptyList() else DeletedLinesRenderer.visualLines(hunk.baselineText)
        val existing = if (isLeaving(hunk.id, EditorReviewKeys.DELETED)) null else deletedMarks.find { it.hunkId == hunk.id }
        if (lines.isEmpty()) {
            if (existing != null) {
                removeRole(hunk.id, EditorReviewKeys.DELETED)
            }
            return
        }
        val offset = hunk.startOffset2.coerceIn(0, editor.document.textLength)
        if (existing != null && existing.offset == offset && existing.text == hunk.baselineText) {
            return
        }
        if (existing != null) {
            removeRole(hunk.id, EditorReviewKeys.DELETED)
        }
        addDeleted(hunk, animate = true)
    }

    private fun syncControls(path: String, hunk: ReviewHunk) {
        val existing = if (isLeaving(hunk.id, EditorReviewKeys.CONTROLS)) null else controlMarks.find { it.hunkId == hunk.id }
        val offset = controlOffset(hunk)
        if (existing != null && existing.offset == offset) {
            rememberRange(existing.renderer, hunk)
            return
        }
        if (existing != null) {
            removeRole(hunk.id, EditorReviewKeys.CONTROLS)
        }
        addControls(path, hunk, animate = true)
    }

    private fun syncGutter(hunk: ReviewHunk) {
        val want = hunk.kind == HunkKind.DELETED
        val existing = highlighters.any {
            it.isValid &&
                it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.GUTTER &&
                it.getUserData(EditorReviewKeys.HUNK_ID) == hunk.id
        }
        if (want && !existing && !isLeaving(hunk.id, EditorReviewKeys.DELETED)) {
            addGutter(hunk, ReviewColors.gutterFor(editor, hunk.kind), "Deleted", wedge = true)
        }
        if (!want && existing) {
            removeRole(hunk.id, EditorReviewKeys.GUTTER)
        }
    }

    private fun startExit(hunkId: String, now: Long) {
        val deleted = slots.find { it.hunkId == hunkId && it.role == EditorReviewKeys.DELETED && !it.motion.leaving }
        if (deleted != null) {
            deleted.motion.leave(now, collapse = true)
            addRestored(deleted, now)
        } else if (!isLeaving(hunkId, EditorReviewKeys.DELETED) && deletedMarks.any { it.hunkId == hunkId }) {
            removeRole(hunkId, EditorReviewKeys.DELETED)
        }
        val green = slots.find { it.hunkId == hunkId && it.role == EditorReviewKeys.GREEN && !it.motion.leaving }
        if (green != null) {
            green.motion.leave(now, collapse = false)
        } else if (!isLeaving(hunkId, EditorReviewKeys.GREEN) && greenMarks.any { it.hunkId == hunkId }) {
            removeRole(hunkId, EditorReviewKeys.GREEN)
        }
        val controls = slots.find { it.hunkId == hunkId && it.role == EditorReviewKeys.CONTROLS && !it.motion.leaving }
        if (controls != null) {
            controls.motion.leave(now, collapse = false)
        } else if (!isLeaving(hunkId, EditorReviewKeys.CONTROLS) && controlMarks.any { it.hunkId == hunkId }) {
            removeRole(hunkId, EditorReviewKeys.CONTROLS)
        }
        removeRole(hunkId, EditorReviewKeys.GUTTER)
        removeRole(hunkId, EditorReviewKeys.WORD)
    }

    private fun addRestored(slot: MotionSlot, now: Long) {
        val text = deletedMarks.find { it.hunkId == slot.hunkId }?.text ?: return
        val offset = slot.inlay?.offset ?: return
        val range = restoredRange(text, offset) ?: return
        val attributes = TextAttributes()
        val base = ReviewColors.restoredBackground
        attributes.backgroundColor = base
        val highlighter = editor.markupModel.addRangeHighlighter(
            range.first,
            range.second,
            HighlighterLayer.ADDITIONAL_SYNTAX,
            attributes,
            HighlighterTargetArea.LINES_IN_RANGE,
        )
        highlighter.putUserData(EditorReviewKeys.HUNK_ID, slot.hunkId)
        highlighter.putUserData(EditorReviewKeys.ROLE, EditorReviewKeys.RESTORED)
        highlighters.add(highlighter)
        val motion = HighlightMotion()
        motion.start(now - Motion.ENTER_MS)
        motion.leave(now, collapse = false)
        slots.add(
            MotionSlot(
                role = EditorReviewKeys.RESTORED,
                hunkId = slot.hunkId,
                motion = motion,
                highlighter = highlighter,
                attributes = attributes,
                base = base,
            ),
        )
    }

    private fun restoredRange(text: String, offset: Int): Pair<Int, Int>? {
        val normalized = text.replace("\r\n", "\n").trimEnd('\n', '\r')
        if (normalized.isEmpty()) {
            return null
        }
        val document = editor.document
        val start = offset.coerceIn(0, document.textLength)
        val end = (start + normalized.length).coerceAtMost(document.textLength)
        if (end <= start) {
            return null
        }
        val slice = document.charsSequence.subSequence(start, end).toString().replace("\r\n", "\n")
        if (slice == normalized) {
            return start to end
        }
        val first = normalized.lineSequence().first()
        if (first.isNotEmpty() && slice.startsWith(first)) {
            return start to (start + first.length).coerceAtMost(document.textLength)
        }
        return null
    }

    private fun isLeaving(hunkId: String, role: String): Boolean {
        return slots.any { it.hunkId == hunkId && it.role == role && it.motion.leaving }
    }

    private fun removeRole(hunkId: String, role: String) {
        if (!editor.isDisposed) {
            val doomedHighlighters = highlighters.filter {
                it.getUserData(EditorReviewKeys.HUNK_ID) == hunkId && it.getUserData(EditorReviewKeys.ROLE) == role
            }
            for (highlighter in doomedHighlighters) {
                if (highlighter.isValid) {
                    editor.markupModel.removeHighlighter(highlighter)
                }
                highlighters.remove(highlighter)
            }
            val doomedInlays = inlays.filter {
                it.getUserData(EditorReviewKeys.HUNK_ID) == hunkId && it.getUserData(EditorReviewKeys.ROLE) == role
            }
            for (inlay in doomedInlays) {
                if (inlay.isValid) {
                    Disposer.dispose(inlay)
                }
                inlays.remove(inlay)
            }
        }
        slots.removeAll { it.hunkId == hunkId && it.role == role }
        if (role == EditorReviewKeys.GREEN) {
            greenMarks.removeAll { it.hunkId == hunkId }
            if (!editor.isDisposed) {
                val words = highlighters.filter {
                    it.getUserData(EditorReviewKeys.HUNK_ID) == hunkId &&
                        it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.WORD
                }
                for (word in words) {
                    if (word.isValid) {
                        editor.markupModel.removeHighlighter(word)
                    }
                    highlighters.remove(word)
                }
            }
        }
        if (role == EditorReviewKeys.DELETED) {
            deletedMarks.removeAll { it.hunkId == hunkId }
        }
        if (role == EditorReviewKeys.CONTROLS) {
            if (overflowRenderer?.hunkId == hunkId) {
                clearOverflow()
            }
            controlMarks.removeAll { it.hunkId == hunkId }
        }
    }

    private fun tick(now: Long) {
        if (disposed || editor.isDisposed) {
            timer.stop()
            return
        }
        var busy = false
        val done = ArrayList<MotionSlot>()
        for (slot in slots) {
            val highlighter = slot.highlighter
            val inlay = slot.inlay
            if (highlighter != null && !highlighter.isValid) {
                done.add(slot)
                continue
            }
            if (inlay != null && !inlay.isValid) {
                done.add(slot)
                continue
            }
            paintSlot(slot, now)
            if (slot.motion.finished(now)) {
                done.add(slot)
            } else if (slot.motion.moving(now)) {
                busy = true
            }
        }
        for (slot in done) {
            removeRole(slot.hunkId, slot.role)
        }
        if (controlMarks.any { it.renderer.hover.moving(now) }) {
            busy = true
            for (mark in controlMarks) {
                repaintControls(mark.renderer)
            }
            cluster?.repaint()
            overflowInlay?.repaint()
        }
        if (!busy) {
            timer.stop()
        }
    }

    private fun paintSlot(slot: MotionSlot, now: Long) {
        val opacity = slot.motion.opacity(now)
        val flash = slot.motion.flash(now)
        val attributes = slot.attributes
        val base = slot.base
        if (attributes != null && base != null) {
            attributes.backgroundColor = if (opacity >= 0.999f && flash <= 0.001f) {
                base
            } else {
                Motion.withAlpha(Motion.mix(base, ReviewColors.flashToward, (flash * 0.65f).coerceIn(0f, 1f)), opacity)
            }
            val highlighter = slot.highlighter
            if (highlighter != null && highlighter.isValid) {
                (highlighter.lineMarkerRenderer as? GutterMark)?.scale = slot.motion.height(now)
                repaintOffsets(highlighter.startOffset, highlighter.endOffset)
            }
        }
        val inlay = slot.inlay ?: return
        if (!inlay.isValid) {
            return
        }
        when (val renderer = inlay.renderer) {
            is DeletedLinesRenderer -> {
                val nextHeight = slot.motion.height(now)
                val before = inlay.heightInPixels
                renderer.reveal = nextHeight
                renderer.opacity = opacity
                if (renderer.calcHeightInPixels(inlay) != before) {
                    inlay.update()
                } else {
                    inlay.repaint()
                }
            }
            is ReviewControlsRenderer -> {
                renderer.reveal = opacity
                inlay.repaint()
            }
        }
    }

    private fun repaintOffsets(start: Int, end: Int) {
        if (editor.isDisposed) {
            return
        }
        val document = editor.document
        val safeStart = start.coerceIn(0, document.textLength)
        val safeEnd = end.coerceIn(safeStart, document.textLength)
        val top = editor.visualPositionToXY(editor.offsetToVisualPosition(safeStart)).y
        val bottom = editor.visualPositionToXY(editor.offsetToVisualPosition(safeEnd)).y
        val y = min(top, bottom)
        val height = max(top, bottom) - y + editor.lineHeight
        val area = editor.scrollingModel.visibleArea
        editor.contentComponent.repaint(area.x, y, area.width.coerceAtLeast(1), height.coerceAtLeast(1))
    }

    private fun syncCluster() {
        if (disposed || editor.isDisposed) {
            return
        }
        if (cluster == null) {
            cluster = runCatching { HunkClusterHost.install(editor, this) }.getOrNull()
        }
        val overlay = cluster ?: return
        val host = overlay.parent
        if (host != null && (overlay.width != host.width || overlay.height != host.height)) {
            overlay.setBounds(0, 0, host.width, host.height)
        }
        val focused = controlMarks.firstOrNull { it.renderer === pointerRenderer && it.renderer.expanded }
            ?: controlMarks.firstOrNull { it.renderer.expanded && it.renderer.reveal > 0.04f }
        for (mark in controlMarks) {
            if (focused == null || mark !== focused) {
                mark.renderer.paintedByOverlay = false
            }
        }
        overlay.follow(focused)
        if (focused != null) {
            repaintControls(focused.renderer)
        }
    }

    private fun repaintControls(renderer: ReviewControlsRenderer?) {
        if (renderer == null || editor.isDisposed) {
            return
        }
        val inlay = inlays.firstOrNull { it.renderer === renderer && it.isValid } ?: return
        inlay.repaint()
    }

    private fun kick() {
        if (!timer.isRunning) {
            timer.start()
        }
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

        /**
         * Lower than the default 0, so inspection and error inlays stay closer
         * to the code and these buttons sit past them.
         */
        private const val CONTROLS_PRIORITY: Int = -100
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

internal data class LocatedControl(
    val renderer: ReviewControlsRenderer,
    val relativeX: Int,
)

internal data class ControlMark(
    val hunkId: String,
    val offset: Int,
    val renderer: ReviewControlsRenderer,
)

private class MotionSlot(
    val role: String,
    val hunkId: String,
    val motion: HighlightMotion,
    val highlighter: RangeHighlighter? = null,
    val inlay: Inlay<*>? = null,
    val attributes: TextAttributes? = null,
    val base: Color? = null,
)
