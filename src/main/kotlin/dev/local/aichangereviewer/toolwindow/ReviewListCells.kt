package dev.local.aichangereviewer.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.local.aichangereviewer.editor.Motion
import dev.local.aichangereviewer.editor.ReviewColors
import dev.local.aichangereviewer.editor.ReviewTheme
import dev.local.aichangereviewer.session.HunkKind
import dev.local.aichangereviewer.session.SkippedFile
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import javax.swing.Icon
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import kotlin.math.sin

internal const val HOVER_INDEX: String = "ai.change.reviewer.hover"
internal const val HOVER_ACTION: String = "ai.change.reviewer.hoverAction"
internal const val ROW_ALPHA: String = "ai.change.reviewer.alpha"
internal const val FILE_STATS: String = "ai.change.reviewer.fileStats"
internal const val HUNKS_OPEN: String = "ai.change.reviewer.hunksOpen"
internal const val CHEVRON_AMOUNT: String = "ai.change.reviewer.chevron"

internal enum class RowAction { ACCEPT, REJECT, DIFF }

internal data class ActionBox(
    val action: RowAction,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

/** Geometry shared by the row renderer and the list's click/hover listeners. */
internal object RowChrome {
    fun boxes(rowWidth: Int, rowHeight: Int, includeDiff: Boolean): List<ActionBox> {
        val size = JBUI.scale(22)
        val y = ((rowHeight - size) / 2).coerceAtLeast(JBUI.scale(2))
        val gap = JBUI.scale(2)
        val margin = JBUI.scale(10)
        val boxes = ArrayList<ActionBox>(3)
        var right = rowWidth - margin
        if (includeDiff) {
            right -= size
            boxes.add(ActionBox(RowAction.DIFF, right, y, size, size))
            right -= gap
        }
        right -= size
        boxes.add(ActionBox(RowAction.REJECT, right, y, size, size))
        right -= gap
        right -= size
        boxes.add(ActionBox(RowAction.ACCEPT, right, y, size, size))
        return boxes
    }

    fun hit(rowWidth: Int, rowHeight: Int, includeDiff: Boolean, x: Int, y: Int): RowAction? {
        return boxes(rowWidth, rowHeight, includeDiff).firstOrNull { box ->
            x >= box.x && x < box.x + box.width && y >= box.y && y < box.y + box.height
        }?.action
    }

    /** Accept and Reject icon buttons aligned with the hunk row header. */
    fun cornerBoxes(rowWidth: Int): List<ActionBox> {
        val size = JBUI.scale(22)
        val gap = JBUI.scale(2)
        val margin = JBUI.scale(10)
        val y = JBUI.scale(5)
        val rejectX = rowWidth - margin - size
        val acceptX = rejectX - gap - size
        return listOf(
            ActionBox(RowAction.ACCEPT, acceptX, y, size, size),
            ActionBox(RowAction.REJECT, rejectX, y, size, size),
        )
    }

    fun hitCorner(rowWidth: Int, x: Int, y: Int): RowAction? {
        return cornerBoxes(rowWidth).firstOrNull { box ->
            x >= box.x && x < box.x + box.width && y >= box.y && y < box.y + box.height
        }?.action
    }

    fun reserve(includeDiff: Boolean): Int {
        val boxes = boxes(JBUI.scale(400), JBUI.scale(40), includeDiff)
        val left = boxes.minOf { it.x }
        return JBUI.scale(400) - left + JBUI.scale(8)
    }
}

internal object FileIcons {
    fun resolve(project: Project, label: String): Icon {
        val current = label.substringAfterLast(" -> ").trim()
        val fileName = current.substringAfterLast('/')
        val base = project.basePath?.trimEnd('/')
        val absolute = if (current.startsWith("/") || base.isNullOrEmpty()) current else "$base/$current"
        val virtual = runCatching { LocalFileSystem.getInstance().findFileByPath(absolute) }.getOrNull()
        val fromFile = virtual?.fileType?.takeUnless { unknown(it) }
        val fromName = runCatching { FileTypeManager.getInstance().getFileTypeByFileName(fileName) }.getOrNull()
            ?.takeUnless { unknown(it) }
        return (fromFile ?: fromName)?.icon ?: AllIcons.FileTypes.Any_type
    }

    private fun unknown(type: com.intellij.openapi.fileTypes.FileType): Boolean {
        return type is UnknownFileType || type.name == "UNKNOWN"
    }
}

/**
 * File row painted directly on a 4px grid.
 *
 * The list model string stays `path  KIND  N hunks, M pending` so existing
 * tests keep reading it directly.
 */
internal class FileChangeRenderer(private val project: Project) : JPanel(), ListCellRenderer<String> {
    private var icon: Icon = AllIcons.FileTypes.Any_type
    private var fileName: String = ""
    private var directory: String = ""
    private var kind: String = ""
    private var pendingCount: Int = 0
    private var note: String = ""
    private var stat: String = ""
    private var hunksOpen = false
    private var expandable = false
    private var firstRow = true
    internal var cardContinued = false
    private var chevronAmount = 0f
    private var selectedRow = false
    private var hoverRow = false
    private var hoveredAction: RowAction? = null
    private var actionsOn = false
    private var dim = 1f

    init {
        isOpaque = true
    }

    override fun getListCellRendererComponent(
        list: JList<out String>,
        value: String,
        index: Int,
        selected: Boolean,
        cellHasFocus: Boolean,
    ): Component {
        val parsed = parse(value.orEmpty())
        val current = parsed.name.substringAfterLast(" -> ").trim()
        fileName = current.substringAfterLast('/').ifEmpty { parsed.name }
        icon = runCatching { FileIcons.resolve(project, parsed.name) }.getOrNull()
            ?: AllIcons.FileTypes.Any_type
        val parent = current.substringBeforeLast('/', "")
        directory = when {
            parsed.name.contains(" -> ") -> parsed.name.substringBeforeLast(" -> ").trim()
            parent.isNotEmpty() -> parent
            else -> ""
        }
        kind = parsed.kind
        note = if (parsed.badge == SkippedFile.TOO_LARGE) parsed.badge else ""
        pendingCount = if (note.isEmpty()) parsed.badge.substringBefore('/').toIntOrNull() ?: 0 else 0
        actionsOn = pendingCount > 0
        expandable = note.isEmpty() && kind != "SKIPPED"
        firstRow = index == 0
        val stats = list.getClientProperty(FILE_STATS) as? List<*>
        stat = stats?.getOrNull(index) as? String ?: ""
        val openName = list.getClientProperty(HUNKS_OPEN) as? String
        hunksOpen = expandable && openName != null && openName == parsed.name
        chevronAmount = if (hunksOpen) {
            (list.getClientProperty(CHEVRON_AMOUNT) as? Float) ?: 1f
        } else {
            0f
        }
        hoverRow = list.getClientProperty(HOVER_INDEX) == index
        hoveredAction = if (hoverRow) list.getClientProperty(HOVER_ACTION) as? RowAction else null
        selectedRow = selected
        dim = rowAlpha(list, index)
        background = UIUtil.getListBackground()
        val rowHeight = if (directory.isEmpty()) JBUI.scale(34) else JBUI.scale(42)
        preferredSize = Dimension(JBUI.scale(240), rowHeight)
        return this
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            if (dim < 0.99f) {
                canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, dim.coerceIn(0.35f, 1f))
            }
            canvas.color = background
            canvas.fillRect(0, 0, width, height)

            if (!firstRow && !hoverRow && !selectedRow) {
                canvas.color = ReviewColors.rowDivider
                canvas.fillRect(JBUI.scale(12), 0, (width - JBUI.scale(24)).coerceAtLeast(0), 1)
            }

            if (hoverRow || selectedRow) {
                val inset = JBUI.scale(6)
                val arc = JBUI.scale(ReviewTheme.RADIUS_SM)
                canvas.color = if (selectedRow) ReviewColors.rowSelection else ReviewColors.rowHover
                canvas.fillRoundRect(
                    inset,
                    JBUI.scale(2),
                    (width - inset * 2).coerceAtLeast(1),
                    (height - JBUI.scale(4)).coerceAtLeast(1),
                    arc,
                    arc,
                )
            }

            if (expandable) {
                paintChevron(canvas, chevronAmount, height)
            }

            val iconX = JBUI.scale(24)
            val iconY = ((height - icon.iconHeight) / 2).coerceAtLeast(0)
            icon.paintIcon(this, canvas, iconX, iconY)
            val textX = iconX + icon.iconWidth + JBUI.scale(8)

            val nameFont = ReviewTheme.regular()
            val pathFont = ReviewTheme.meta()
            val statFont = ReviewTheme.mono(-1.5f)
            canvas.font = nameFont
            val nameMetrics = canvas.fontMetrics
            canvas.font = pathFont
            val pathMetrics = canvas.fontMetrics
            canvas.font = statFont
            val statMetrics = canvas.fontMetrics

            val showActions = actionsOn && (hoverRow || selectedRow)
            val actionBoxes = if (showActions) RowChrome.boxes(width, height, includeDiff = true) else emptyList()
            val statWidth = measureDiffStat(statMetrics, stat)
            val showStatWithActions = showActions && stat.isNotEmpty() && width >= JBUI.scale(310)
            val rightMargin = JBUI.scale(12)

            val rightOccupied = when {
                showActions -> {
                    val buttonsSpan = width - actionBoxes.minOf { it.x }
                    buttonsSpan + JBUI.scale(8) + if (showStatWithActions) statWidth + JBUI.scale(10) else 0
                }
                note.isNotEmpty() -> {
                    canvas.font = ReviewTheme.meta()
                    canvas.fontMetrics.stringWidth(note) + JBUI.scale(28)
                }
                stat.isNotEmpty() -> rightMargin + statWidth + JBUI.scale(10)
                pendingCount > 0 -> rightMargin + JBUI.scale(32)
                else -> rightMargin
            }

            val kindText = kindLetter(kind)
            val kindReserve = if (kindText.isNotEmpty()) JBUI.scale(24) else 0
            val nameLimit = (width - textX - rightOccupied - kindReserve).coerceAtLeast(JBUI.scale(32))
            val pathLimit = (width - textX - rightOccupied).coerceAtLeast(JBUI.scale(32))

            val gap = if (directory.isEmpty()) 0 else JBUI.scale(2)
            val block = nameMetrics.height + if (directory.isEmpty()) 0 else pathMetrics.height + gap
            var baseline = (height - block) / 2 + nameMetrics.ascent

            canvas.font = nameFont
            canvas.color = UIUtil.getListForeground()
            val shownName = clipText(nameMetrics, fileName, nameLimit)
            canvas.drawString(shownName, textX, baseline)

            if (kindText.isNotEmpty()) {
                val kindX = textX + nameMetrics.stringWidth(shownName) + JBUI.scale(6)
                paintKindTag(canvas, kindX, baseline, kindText, kindColor(kind))
            }

            if (directory.isNotEmpty()) {
                baseline += nameMetrics.descent + gap + pathMetrics.ascent
                canvas.font = pathFont
                canvas.color = ReviewColors.mutedText
                canvas.drawString(clipText(pathMetrics, directory, pathLimit), textX, baseline)
            }

            if (showActions) {
                paintRowActions(canvas, actionBoxes, hoveredAction)
                if (showStatWithActions) {
                    val statRight = actionBoxes.minOf { it.x } - JBUI.scale(8)
                    paintDiffStat(canvas, statFont, statRight, height, stat)
                }
            } else if (note.isNotEmpty()) {
                drawBadge(canvas, width, height, note)
            } else if (stat.isNotEmpty()) {
                paintDiffStat(canvas, statFont, width - rightMargin, height, stat)
            } else if (pendingCount > 0) {
                drawBadge(canvas, width, height, pendingCount.toString())
            }
        } finally {
            canvas.dispose()
        }
    }

    companion object {
        fun parse(value: String): ParsedRow {
            val pendingMarker = value.lastIndexOf("  ")
            if (pendingMarker < 0) {
                return ParsedRow(value, "", "", value)
            }
            val badgeSource = value.substring(pendingMarker + 2)
            val head = value.substring(0, pendingMarker)
            val kindMarker = head.lastIndexOf("  ")
            if (kindMarker < 0) {
                return ParsedRow(head, "", badgeText(badgeSource), value)
            }
            val name = head.substring(0, kindMarker)
            val kind = head.substring(kindMarker + 2)
            return ParsedRow(name, kind, badgeText(badgeSource), value)
        }

        private fun badgeText(source: String): String {
            val hunks = Regex("""(\d+)\s+hunk""").find(source)?.groupValues?.get(1)
            val pending = Regex("""(\d+)\s+pending""").find(source)?.groupValues?.get(1)
            if (hunks != null && pending != null) {
                return "$pending/$hunks"
            }
            return source
        }
    }
}

internal data class ParsedRow(
    val name: String,
    val kind: String,
    val badge: String,
    val raw: String,
)

/**
 * Nested hunk row under an expanded file.
 *
 * Uses a vertical tree guide connecting back to the parent file's chevron,
 * a compact header with per-button hover actions, and an inset mini-diff box.
 */
internal class HunkRenderer : JPanel(), ListCellRenderer<String> {
    private var lineLabelText: String = ""
    private var kindLabelText: String = ""
    private var previewText: String = ""
    private var status: String = "PENDING"
    private var markColor: java.awt.Color = ReviewColors.kindModified
    private var titleColor: java.awt.Color = UIUtil.getLabelForeground()
    private var selectedRow = false
    private var hoverRow = false
    private var hoveredAction: RowAction? = null
    private var actionsOn = false
    private var dim = 1f
    internal var closesCard = false

    init {
        isOpaque = true
    }

    override fun getListCellRendererComponent(
        list: JList<out String>,
        value: String,
        index: Int,
        selected: Boolean,
        cellHasFocus: Boolean,
    ): Component {
        val raw = value.orEmpty().substringBefore('\u001f')
        val snippet = value.orEmpty().substringAfter('\u001f', "")
        val parts = raw.split("  ")
        val kind = parts.getOrNull(1).orEmpty()
        status = parts.getOrNull(2).orEmpty().ifEmpty { "PENDING" }
        lineLabelText = prettyLine(parts.firstOrNull().orEmpty())
        kindLabelText = prettyKind(kind)
        previewText = if (snippet.isNotEmpty()) snippet else parts.drop(3).joinToString("  ")
        markColor = kindColor(kind)
        actionsOn = status == "PENDING"
        hoverRow = list.getClientProperty(HOVER_INDEX) == index
        hoveredAction = if (hoverRow) list.getClientProperty(HOVER_ACTION) as? RowAction else null
        selectedRow = selected
        val faded = status == "ACCEPTED" || status == "REJECTED"
        dim = if (faded) rowAlpha(list, index).coerceAtMost(0.70f) else rowAlpha(list, index)
        titleColor = if (faded) ReviewColors.mutedText else UIUtil.getListForeground()
        background = UIUtil.getListBackground()
        val previewLines = previewText.lineSequence().count { it.isNotEmpty() }.coerceIn(0, MiniDiff.MAX_LINES)
        val previewHeight = if (previewLines > 0) {
            JBUI.scale(4) + JBUI.scale(8) + previewLines * JBUI.scale(17)
        } else {
            0
        }
        val totalHeight = JBUI.scale(6) + JBUI.scale(20) + previewHeight + JBUI.scale(6)
        preferredSize = Dimension(JBUI.scale(240), totalHeight)
        return this
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            if (dim < 0.99f) {
                canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, dim.coerceIn(0.35f, 1f))
            }
            canvas.color = background
            canvas.fillRect(0, 0, width, height)

            // Vertical tree guide under the parent file's chevron.
            val guideX = JBUI.scale(14)
            val guideBottom = if (closesCard) (height - JBUI.scale(6)).coerceAtLeast(0) else height
            canvas.color = ReviewColors.indentGuide
            canvas.fillRect(guideX, 0, 1, guideBottom)

            val cardLeft = JBUI.scale(24)
            val cardRight = width - JBUI.scale(8)
            val cardWidth = (cardRight - cardLeft).coerceAtLeast(1)
            val arc = JBUI.scale(ReviewTheme.RADIUS_SM)

            if (hoverRow || selectedRow) {
                canvas.color = if (selectedRow) ReviewColors.rowSelection else ReviewColors.rowHover
                canvas.fillRoundRect(cardLeft, JBUI.scale(2), cardWidth, (height - JBUI.scale(4)).coerceAtLeast(1), arc, arc)
            }

            if (selectedRow) {
                val railW = JBUI.scale(2)
                canvas.color = markColor
                canvas.fillRoundRect(
                    cardLeft + JBUI.scale(2),
                    JBUI.scale(6),
                    railW,
                    (height - JBUI.scale(12)).coerceAtLeast(railW),
                    railW,
                    railW,
                )
            }

            val headerTop = JBUI.scale(6)
            val headerH = JBUI.scale(20)
            val dotX = cardLeft + JBUI.scale(12)
            val dotY = headerTop + headerH / 2
            drawStatusMark(canvas, dotX, dotY, status, markColor)

            val textX = cardLeft + JBUI.scale(22)
            val nameFont = ReviewTheme.regular()
            val kindFont = ReviewTheme.meta()
            val previewFont = ReviewTheme.mono(-1f)
            canvas.font = nameFont
            val nameMetrics = canvas.fontMetrics
            canvas.font = kindFont
            val kindMetrics = canvas.fontMetrics
            canvas.font = previewFont
            val previewMetrics = canvas.fontMetrics

            val showActions = actionsOn && (hoverRow || selectedRow)
            val titleReserve = if (showActions) JBUI.scale(58) else JBUI.scale(12)
            val titleLimit = (cardRight - textX - titleReserve).coerceAtLeast(JBUI.scale(24))
            val titleBaseline = headerTop + (headerH - nameMetrics.height) / 2 + nameMetrics.ascent

            canvas.font = nameFont
            canvas.color = titleColor
            val shownLine = clipText(nameMetrics, lineLabelText, titleLimit)
            canvas.drawString(shownLine, textX, titleBaseline)

            if (kindLabelText.isNotEmpty()) {
                val suffix = " · $kindLabelText"
                val used = nameMetrics.stringWidth(shownLine)
                val remaining = titleLimit - used
                if (remaining > JBUI.scale(24)) {
                    canvas.font = kindFont
                    canvas.color = ReviewColors.mutedText
                    canvas.drawString(clipText(kindMetrics, suffix, remaining), textX + used, titleBaseline)
                }
            }

            val previewLines = previewText.split('\n').filter { it.isNotEmpty() }.take(MiniDiff.MAX_LINES)
            if (previewLines.isNotEmpty()) {
                val boxX = cardLeft + JBUI.scale(8)
                val boxY = headerTop + headerH + JBUI.scale(4)
                val boxW = (cardRight - JBUI.scale(8) - boxX).coerceAtLeast(JBUI.scale(24))
                val lineH = JBUI.scale(17)
                val boxPadV = JBUI.scale(4)
                val boxH = boxPadV * 2 + previewLines.size * lineH
                val boxArc = JBUI.scale(ReviewTheme.RADIUS_SM)

                canvas.color = ReviewColors.subtleSurface
                canvas.fillRoundRect(boxX, boxY, boxW, boxH, boxArc, boxArc)
                canvas.color = ReviewColors.hairline
                canvas.drawRoundRect(boxX, boxY, boxW - 1, boxH - 1, boxArc, boxArc)

                canvas.font = previewFont
                val codePadX = JBUI.scale(6)
                val codeLimit = (boxW - codePadX * 2).coerceAtLeast(JBUI.scale(16))
                var rowY = boxY + boxPadV
                for (line in previewLines) {
                    val addedLine = line.startsWith("+")
                    val removedLine = line.startsWith("-")
                    val blank = line.endsWith("(blank line)")
                    if (addedLine || removedLine) {
                        canvas.color = if (addedLine) {
                            Motion.withAlpha(ReviewColors.kindAdded, 0.11f)
                        } else {
                            Motion.withAlpha(ReviewColors.kindDeleted, 0.11f)
                        }
                        canvas.fillRoundRect(
                            boxX + JBUI.scale(2),
                            rowY,
                            (boxW - JBUI.scale(4)).coerceAtLeast(1),
                            lineH,
                            JBUI.scale(3),
                            JBUI.scale(3),
                        )
                    }
                    canvas.color = when {
                        blank -> ReviewColors.mutedText
                        addedLine -> ReviewColors.kindAdded
                        removedLine -> ReviewColors.kindDeleted
                        else -> ReviewColors.mutedText
                    }
                    val textY = rowY + (lineH - previewMetrics.height) / 2 + previewMetrics.ascent
                    canvas.drawString(clipText(previewMetrics, line, codeLimit), boxX + codePadX, textY)
                    rowY += lineH
                }
            }

            if (showActions) {
                paintCornerActions(canvas, RowChrome.cornerBoxes(width), hoveredAction)
            }
        } finally {
            canvas.dispose()
        }
    }
}

/** Full-bleed crisp 2px progress track embedded along the bottom edge of the header. */
internal class ThinProgress : JPanel() {
    var fraction: Float = 0f

    init {
        isOpaque = false
        preferredSize = Dimension(10, JBUI.scale(3))
        maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(3))
        alignmentX = LEFT_ALIGNMENT
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            val bar = JBUI.scale(2).coerceAtLeast(1)
            val y = height - bar
            canvas.color = ReviewColors.barTrack
            canvas.fillRect(0, y, width, bar)
            val filled = (width * fraction.coerceIn(0f, 1f)).toInt()
            if (filled > 0) {
                canvas.color = ReviewColors.barProgress
                canvas.fillRect(0, y, filled.coerceAtLeast(bar), bar)
            }
        } finally {
            canvas.dispose()
        }
    }
}

/** Small live status dot. [phase] pulses softly while capture is running and motion is on. */
internal class CaptureDot : JPanel() {
    var active: Boolean = false
    var phase: Float = 1f

    init {
        isOpaque = false
        preferredSize = Dimension(JBUI.scale(10), JBUI.scale(10))
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val size = JBUI.scale(6)
            val x = (width - size) / 2
            val y = (height - size) / 2
            canvas.color = if (active) {
                val alpha = Motion.mix(0.45f, 1f, phase.coerceIn(0f, 1f))
                Motion.withAlpha(ReviewColors.captureDot, alpha)
            } else {
                ReviewColors.idleDot
            }
            canvas.fillOval(x, y, size, size)
        } finally {
            canvas.dispose()
        }
    }

    companion object {
        fun pulse(now: Long): Float {
            val cycle = 1600.0
            val angle = (now % cycle.toLong()) / cycle * Math.PI * 2.0
            return (0.5 + 0.5 * sin(angle)).toFloat()
        }
    }
}

/** Native flat IDE header strip with subtle surface fill and bottom hairline divider. */
internal class HeaderBar : JPanel(BorderLayout()) {
    init {
        isOpaque = false
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.color = ReviewColors.headerSurface
            canvas.fillRect(0, 0, width, height)
            canvas.color = ReviewColors.hairline
            canvas.fillRect(0, height - 1, width, 1)
        } finally {
            canvas.dispose()
        }
    }
}

/** Compact status pill (Idle / Capturing) that tints softly when capture is active. */
internal class StatusPill : JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(4), 0)) {
    var capturing: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                repaint()
            }
        }

    init {
        isOpaque = false
        border = JBUI.Borders.empty(2, 6, 2, 8)
        alignmentY = CENTER_ALIGNMENT
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = JBUI.scale(ReviewTheme.RADIUS_SM)
            canvas.color = if (capturing) ReviewColors.captureChipFill else ReviewColors.chipFill
            canvas.fillRoundRect(0, 0, width, height, arc, arc)
        } finally {
            canvas.dispose()
        }
    }
}

private fun paintCornerActions(canvas: Graphics2D, boxes: List<ActionBox>, hoveredAction: RowAction?) {
    canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    canvas.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    val arc = JBUI.scale(ReviewTheme.RADIUS_SM)
    for (box in boxes) {
        val accept = box.action == RowAction.ACCEPT
        val hovered = hoveredAction == box.action
        val fill = when {
            hovered && accept -> ReviewColors.rowAcceptHover
            hovered -> ReviewColors.rowRejectHover
            else -> ReviewColors.rowActionFill
        }
        if (fill.alpha > 0) {
            canvas.color = fill
            canvas.fillRoundRect(box.x, box.y, box.width, box.height, arc, arc)
        }
        canvas.color = when {
            accept -> ReviewColors.kindAdded
            hovered -> ReviewColors.kindDeleted
            else -> ReviewColors.ghostText
        }
        canvas.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val cx = box.x + box.width / 2f
        val cy = box.y + box.height / 2f
        val path = Path2D.Float()
        if (accept) {
            path.moveTo(cx - JBUIScale.scale(3.8f), cy + JBUIScale.scale(0.3f))
            path.lineTo(cx - JBUIScale.scale(1.1f), cy + JBUIScale.scale(3.0f))
            path.lineTo(cx + JBUIScale.scale(4.0f), cy - JBUIScale.scale(2.8f))
        } else {
            val arm = JBUIScale.scale(3.0f)
            path.moveTo(cx - arm, cy - arm)
            path.lineTo(cx + arm, cy + arm)
            path.moveTo(cx + arm, cy - arm)
            path.lineTo(cx - arm, cy + arm)
        }
        canvas.draw(path)
    }
}

private fun paintKindTag(canvas: Graphics2D, x: Int, baseline: Int, letter: String, color: java.awt.Color) {
    canvas.font = ReviewTheme.mono(-2f).deriveFont(Font.BOLD)
    val metrics = canvas.fontMetrics
    val padX = JBUI.scale(4)
    val badgeW = metrics.stringWidth(letter) + padX * 2
    val badgeH = JBUI.scale(15)
    val y = baseline - metrics.ascent + (metrics.height - badgeH) / 2
    val arc = JBUI.scale(4)
    canvas.color = Motion.withAlpha(color, 0.14f)
    canvas.fillRoundRect(x, y, badgeW, badgeH, arc, arc)
    canvas.color = color
    canvas.drawString(letter, x + padX, y + (badgeH - metrics.height) / 2 + metrics.ascent)
}

private fun measureDiffStat(metrics: java.awt.FontMetrics, stat: String): Int {
    val parts = stat.split(' ').filter { it.isNotEmpty() }
    if (parts.isEmpty()) {
        return 0
    }
    val gap = JBUI.scale(6)
    return parts.sumOf { metrics.stringWidth(it) } + gap * (parts.size - 1)
}

private fun paintDiffStat(canvas: Graphics2D, font: Font, rightEdge: Int, cellHeight: Int, stat: String) {
    val parts = stat.split(' ').filter { it.isNotEmpty() }
    if (parts.isEmpty()) {
        return
    }
    canvas.font = font
    val metrics = canvas.fontMetrics
    val gap = JBUI.scale(6)
    val total = parts.sumOf { metrics.stringWidth(it) } + gap * (parts.size - 1)
    var x = rightEdge - total
    val y = (cellHeight - metrics.height) / 2 + metrics.ascent
    for (part in parts) {
        canvas.color = if (part.startsWith("+")) ReviewColors.kindAdded else ReviewColors.kindDeleted
        canvas.drawString(part, x, y)
        x += metrics.stringWidth(part) + gap
    }
}

private fun paintRowActions(canvas: Graphics2D, boxes: List<ActionBox>, hoveredAction: RowAction?) {
    canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    canvas.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    val marks = boxes.filter { it.action != RowAction.DIFF }
    val diff = boxes.filter { it.action == RowAction.DIFF }
    paintCornerActions(canvas, marks, hoveredAction)
    val arc = JBUI.scale(ReviewTheme.RADIUS_SM)
    for (box in diff) {
        val hovered = hoveredAction == RowAction.DIFF
        if (hovered) {
            canvas.color = ReviewColors.rowActionHover
            canvas.fillRoundRect(box.x, box.y, box.width, box.height, arc, arc)
        }
        canvas.color = if (hovered) ReviewColors.captionText else ReviewColors.ghostText
        canvas.stroke = BasicStroke(1.35f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val cx = box.x + box.width / 2f
        val cy = box.y + box.height / 2f
        val path = Path2D.Float()
        // Crisp bidirectional diff arrows.
        path.moveTo(cx - JBUIScale.scale(4f), cy - JBUIScale.scale(2f))
        path.lineTo(cx + JBUIScale.scale(3.5f), cy - JBUIScale.scale(2f))
        path.moveTo(cx + JBUIScale.scale(1.5f), cy - JBUIScale.scale(4f))
        path.lineTo(cx + JBUIScale.scale(3.5f), cy - JBUIScale.scale(2f))
        path.lineTo(cx + JBUIScale.scale(1.5f), cy)
        path.moveTo(cx + JBUIScale.scale(4f), cy + JBUIScale.scale(2f))
        path.lineTo(cx - JBUIScale.scale(3.5f), cy + JBUIScale.scale(2f))
        path.moveTo(cx - JBUIScale.scale(1.5f), cy)
        path.lineTo(cx - JBUIScale.scale(3.5f), cy + JBUIScale.scale(2f))
        path.lineTo(cx - JBUIScale.scale(1.5f), cy + JBUIScale.scale(4f))
        canvas.draw(path)
    }
}

private fun drawBadge(canvas: Graphics2D, cellWidth: Int, cellHeight: Int, text: String) {
    canvas.font = ReviewTheme.meta()
    val metrics = canvas.fontMetrics
    val padX = JBUI.scale(6)
    val badgeW = metrics.stringWidth(text) + padX * 2
    val badgeH = JBUI.scale(18)
    val badgeX = cellWidth - badgeW - JBUI.scale(10)
    val badgeY = (cellHeight - badgeH) / 2
    val arc = JBUI.scale(4)
    canvas.color = ReviewColors.badgeFill
    canvas.fillRoundRect(badgeX, badgeY, badgeW, badgeH, arc, arc)
    canvas.color = ReviewColors.badgeText
    canvas.drawString(text, badgeX + padX, badgeY + (badgeH - metrics.height) / 2 + metrics.ascent)
}

private fun drawStatusMark(canvas: Graphics2D, centerX: Int, centerY: Int, mode: String, color: java.awt.Color) {
    when (mode) {
        "ACCEPTED" -> {
            canvas.color = ReviewColors.kindAdded
            canvas.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val path = Path2D.Float()
            path.moveTo(centerX - JBUIScale.scale(3.2f), centerY.toFloat())
            path.lineTo(centerX - JBUIScale.scale(0.8f), centerY + JBUIScale.scale(2.4f))
            path.lineTo(centerX + JBUIScale.scale(3.6f), centerY - JBUIScale.scale(2.4f))
            canvas.draw(path)
        }
        "REJECTED" -> {
            canvas.color = ReviewColors.kindDeleted
            canvas.stroke = BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val arm = JBUIScale.scale(2.6f)
            val path = Path2D.Float()
            path.moveTo(centerX - arm, centerY - arm)
            path.lineTo(centerX + arm, centerY + arm)
            path.moveTo(centerX + arm, centerY - arm)
            path.lineTo(centerX - arm, centerY + arm)
            canvas.draw(path)
        }
        else -> {
            val size = JBUI.scale(6)
            canvas.color = color
            canvas.fillOval(centerX - size / 2, centerY - size / 2, size, size)
        }
    }
}

private fun clipText(metrics: java.awt.FontMetrics, text: String, maxWidth: Int): String {
    if (text.isEmpty() || maxWidth <= 0 || metrics.stringWidth(text) <= maxWidth) {
        return text
    }
    val ellipsis = "…"
    var end = text.length
    while (end > 0 && metrics.stringWidth(text.substring(0, end) + ellipsis) > maxWidth) {
        end -= 1
    }
    return text.substring(0, end) + ellipsis
}

private fun rowAlpha(list: JList<*>, index: Int): Float {
    val values = list.getClientProperty(ROW_ALPHA) as? List<*> ?: return 1f
    return (values.getOrNull(index) as? Float) ?: 1f
}

internal fun kindLetter(kind: String): String {
    return when (kind) {
        "CREATED", HunkKind.ADDED.name -> "A"
        "DELETED", HunkKind.DELETED.name -> "D"
        "RENAMED" -> "R"
        "MODIFIED", HunkKind.MODIFIED.name -> "M"
        "SKIPPED" -> ""
        else -> kind.take(1)
    }
}

internal fun kindColor(kind: String): java.awt.Color {
    return when (kind) {
        "CREATED", HunkKind.ADDED.name -> ReviewColors.kindAdded
        "DELETED", HunkKind.DELETED.name -> ReviewColors.kindDeleted
        else -> ReviewColors.kindModified
    }
}

private fun prettyLine(raw: String): String {
    return when {
        raw.startsWith("lines ") -> "Lines " + raw.removePrefix("lines ")
        raw.startsWith("line ") -> "Line " + raw.removePrefix("line ")
        else -> raw
    }
}

private fun prettyKind(kind: String): String {
    if (kind.isEmpty()) {
        return ""
    }
    return kind.lowercase().replaceFirstChar { char ->
        if (char.isLowerCase()) char.titlecase() else char.toString()
    }
}

/** One row in the tool window: a file header, or a hunk nested under the open file. */
internal data class AccordionRow(
    val fileIndex: Int,
    val hunkIndex: Int,
    val text: String,
)

internal class AccordionRenderer(project: Project) : ListCellRenderer<AccordionRow> {
    private val files = FileChangeRenderer(project)
    private val hunks = HunkRenderer()

    override fun getListCellRendererComponent(
        list: JList<out AccordionRow>,
        value: AccordionRow,
        index: Int,
        isSelected: Boolean,
        cellHasFocus: Boolean,
    ): Component {
        val model = list.model
        val next = if (index + 1 < model.size) model.getElementAt(index + 1) else null
        val moreHunks = next != null && value.fileIndex >= 0 && next.fileIndex == value.fileIndex && next.hunkIndex >= 0
        @Suppress("UNCHECKED_CAST")
        val strings = list as JList<String>
        return if (value.hunkIndex < 0) {
            files.cardContinued = moreHunks
            files.getListCellRendererComponent(strings, value.text, index, isSelected, cellHasFocus)
        } else {
            hunks.closesCard = !moreHunks
            hunks.getListCellRendererComponent(strings, value.text, index, isSelected, cellHasFocus)
        }
    }
}

private fun paintChevron(canvas: Graphics2D, amount: Float, height: Int) {
    val copy = canvas.create() as Graphics2D
    try {
        copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        copy.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        copy.translate(JBUI.scale(14).toDouble(), height / 2.0)
        // 0 points right (collapsed); 90 degrees clockwise points down (expanded).
        copy.rotate(Math.toRadians(amount.coerceIn(0f, 1f) * 90.0))
        copy.color = ReviewColors.mutedText
        copy.stroke = BasicStroke(1.35f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val arm = JBUIScale.scale(3.2f)
        val back = -arm * 0.45f
        val tip = arm * 0.55f
        val path = Path2D.Float()
        path.moveTo(back, -arm)
        path.lineTo(tip, 0f)
        path.lineTo(back, arm)
        copy.draw(path)
    } finally {
        copy.dispose()
    }
}
