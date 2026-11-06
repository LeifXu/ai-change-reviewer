package dev.local.aichangereviewer.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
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
import javax.swing.Icon
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import kotlin.math.min
import kotlin.math.sin

internal const val HOVER_INDEX: String = "ai.change.reviewer.hover"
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

/** Geometry shared by the row renderer and the list's click listener. */
internal object RowChrome {
    fun boxes(rowWidth: Int, rowHeight: Int, includeDiff: Boolean): List<ActionBox> {
        val height = JBUI.scale(22)
        val y = ((rowHeight - height) / 2).coerceAtLeast(JBUI.scale(2))
        val gap = JBUI.scale(4)
        val margin = JBUI.scale(8)
        val acceptW = JBUI.scale(62)
        val rejectW = JBUI.scale(58)
        val diffW = JBUI.scale(22)
        val boxes = ArrayList<ActionBox>(3)
        var right = rowWidth - margin
        if (includeDiff) {
            right -= diffW
            boxes.add(ActionBox(RowAction.DIFF, right, y, diffW, height))
            right -= gap
        }
        right -= rejectW
        boxes.add(ActionBox(RowAction.REJECT, right, y, rejectW, height))
        right -= gap
        right -= acceptW
        boxes.add(ActionBox(RowAction.ACCEPT, right, y, acceptW, height))
        return boxes
    }

    fun hit(rowWidth: Int, rowHeight: Int, includeDiff: Boolean, x: Int, y: Int): RowAction? {
        return boxes(rowWidth, rowHeight, includeDiff).firstOrNull { box ->
            x >= box.x && x < box.x + box.width && y >= box.y && y < box.y + box.height
        }?.action
    }

    /** Accept and Reject icons pinned to the hunk card's top-right corner. */
    fun cornerBoxes(rowWidth: Int): List<ActionBox> {
        val size = JBUI.scale(22)
        val gap = JBUI.scale(4)
        val margin = JBUI.scale(10)
        val y = JBUI.scale(6)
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
 * File row. The list model string stays `path  KIND  N hunks, M pending` so tests
 * keep reading it. Painting is done here, not by child labels: a cell renderer
 * that relies on BoxLayout often validates too late and draws an empty row.
 */
internal class FileChangeRenderer(private val project: Project) : JPanel(), ListCellRenderer<String> {
    private var icon: Icon = AllIcons.FileTypes.Any_type
    private var fileName: String = ""
    private var directory: String = ""
    private var kind: String = ""
    private var pendingCount: Int = 0
    private var note: String = ""
    private var stat: String = ""
    private var hunksOpen = true
    internal var cardContinued = false
    private var chevronAmount = 1f
    private var selectedRow = false
    private var hoverRow = false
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
        val stats = list.getClientProperty(FILE_STATS) as? List<*>
        stat = stats?.getOrNull(index) as? String ?: ""
        val openName = list.getClientProperty(HUNKS_OPEN) as? String
        hunksOpen = openName != null && openName == parsed.name
        chevronAmount = (list.getClientProperty(CHEVRON_AMOUNT) as? Float) ?: if (hunksOpen) 1f else 0f
        hoverRow = list.getClientProperty(HOVER_INDEX) == index
        selectedRow = selected
        dim = rowAlpha(list, index)
        background = UIUtil.getListBackground()
        preferredSize = Dimension(JBUI.scale(240), JBUI.scale(52))
        return this
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            if (dim < 0.99f) {
                canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, dim.coerceIn(0.35f, 1f))
            }
            canvas.color = background
            canvas.fillRect(0, 0, width, height)
            val wash = if (selectedRow && !cardContinued) ReviewColors.rowSelection else if (hoverRow && !cardContinued) ReviewColors.rowHover else null
            paintSharedCard(
                canvas,
                width,
                height,
                if (cardContinued) CardEdge.OPEN_TOP else CardEdge.CLOSED,
                wash,
            )
            paintChevron(canvas, chevronAmount, height)
            val left = JBUI.scale(22)
            val iconY = ((height - icon.iconHeight) / 2).coerceAtLeast(0)
            icon.paintIcon(this, canvas, left, iconY)
            val textX = left + icon.iconWidth + JBUI.scale(8)
            val nameFont = UIUtil.getLabelFont().deriveFont(Font.PLAIN)
            val pathFont = nameFont.deriveFont((nameFont.size2D - 1f).coerceAtLeast(10f))
            canvas.font = nameFont
            val nameMetrics = canvas.fontMetrics
            canvas.font = pathFont
            val pathMetrics = canvas.fontMetrics
            val gap = if (directory.isEmpty()) 0 else JBUI.scale(1)
            val block = nameMetrics.height + if (directory.isEmpty()) 0 else pathMetrics.height + gap
            var baseline = (height - block) / 2 + nameMetrics.ascent
            val reserve = when {
                actionsOn -> RowChrome.reserve(includeDiff = true) + JBUI.scale(72)
                note.isNotEmpty() -> JBUI.scale(150)
                else -> JBUI.scale(72)
            }
            val textLimit = (width - textX - reserve).coerceAtLeast(JBUI.scale(24))
            canvas.font = nameFont
            canvas.color = UIUtil.getListForeground()
            val shownName = clipText(nameMetrics, fileName, textLimit)
            canvas.drawString(shownName, textX, baseline)
            val kindText = kindLetter(kind)
            if (kindText.isNotEmpty()) {
                val kindX = textX + nameMetrics.stringWidth(shownName) + JBUI.scale(8)
                paintKindBadge(canvas, kindX, baseline, kindText, kindColor(kind))
            }
            if (directory.isNotEmpty()) {
                baseline += nameMetrics.descent + gap + pathMetrics.ascent
                canvas.font = pathFont
                canvas.color = ReviewColors.mutedText
                canvas.drawString(clipText(pathMetrics, directory, textLimit), textX, baseline)
            }
            if (actionsOn) {
                val boxes = RowChrome.boxes(width, height, includeDiff = true)
                paintRowActions(canvas, boxes)
                if (stat.isNotEmpty()) {
                    val right = boxes.minOf { it.x } - JBUI.scale(8)
                    paintDiffStat(canvas, right, height, stat)
                }
            } else if (note.isNotEmpty()) {
                drawBadge(canvas, width, height, note)
            } else if (stat.isNotEmpty()) {
                paintDiffStat(canvas, width - JBUI.scale(ReviewTheme.SPACE_MD), height, stat)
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

internal class HunkRenderer : JPanel(), ListCellRenderer<String> {
    private var titleText: String = ""
    private var previewText: String = ""
    private var status: String = "PENDING"
    private var markColor: java.awt.Color = ReviewColors.kindModified
    private var titleColor: java.awt.Color = UIUtil.getLabelForeground()
    private var selectedRow = false
    private var hoverRow = false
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
        val line = prettyLine(parts.firstOrNull().orEmpty())
        val kindName = prettyKind(kind)
        titleText = if (kindName.isEmpty()) line else "$line · $kindName"
        previewText = if (snippet.isNotEmpty()) snippet else parts.drop(3).joinToString("  ")
        markColor = kindColor(kind)
        actionsOn = status == "PENDING"
        hoverRow = list.getClientProperty(HOVER_INDEX) == index
        selectedRow = selected
        val faded = status == "ACCEPTED" || status == "REJECTED"
        dim = if (faded) rowAlpha(list, index).coerceAtMost(0.72f) else rowAlpha(list, index)
        titleColor = if (faded) ReviewColors.mutedText else UIUtil.getListForeground()
        background = UIUtil.getListBackground()
        val previewLines = previewText.lineSequence().count { it.isNotEmpty() }.coerceIn(0, MiniDiff.MAX_LINES)
        preferredSize = Dimension(JBUI.scale(240), JBUI.scale(28) + JBUI.scale(18) * (1 + previewLines))
        return this
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            if (dim < 0.99f) {
                canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, dim.coerceIn(0.35f, 1f))
            }
            canvas.color = background
            canvas.fillRect(0, 0, width, height)
            val wash = when {
                selectedRow -> Motion.withAlpha(markColor, 0.10f)
                hoverRow -> ReviewColors.rowHover
                else -> null
            }
            paintSharedCard(
                canvas,
                width,
                height,
                if (closesCard) CardEdge.CLOSE_BOTTOM else CardEdge.MIDDLE,
                wash,
            )
            val inset = JBUI.scale(6)
            canvas.color = ReviewColors.cardLine
            canvas.drawLine(inset + JBUI.scale(12), 0, width - inset - JBUI.scale(12), 0)
            if (selectedRow) {
                val bar = JBUI.scale(3)
                canvas.color = markColor
                canvas.fillRoundRect(
                    inset + JBUI.scale(4),
                    JBUI.scale(8),
                    bar,
                    (height - JBUI.scale(16)).coerceAtLeast(bar),
                    bar,
                    bar,
                )
            }
            val left = JBUI.scale(28)
            drawStatusMark(canvas, left, JBUI.scale(16), status, markColor)
            val textX = left + JBUI.scale(16)
            val nameFont = UIUtil.getLabelFont().deriveFont(Font.PLAIN)
            val previewFont = editorFont()
            canvas.font = nameFont
            val nameMetrics = canvas.fontMetrics
            canvas.font = previewFont
            val previewMetrics = canvas.fontMetrics
            val showPreview = previewText.isNotEmpty()
            var baseline = JBUI.scale(8) + nameMetrics.ascent
            val edgePad = JBUI.scale(16)
            val titleReserve = if (hoverRow && actionsOn) JBUI.scale(56) else edgePad
            val titleLimit = (width - textX - titleReserve).coerceAtLeast(JBUI.scale(24))
            val rowLeft = inset + JBUI.scale(8)
            val rowRight = width - inset - JBUI.scale(8)
            val rowWidth = (rowRight - rowLeft).coerceAtLeast(JBUI.scale(24))
            val previewLimit = (rowRight - textX).coerceAtLeast(JBUI.scale(24))
            canvas.font = nameFont
            canvas.color = titleColor
            canvas.drawString(clipText(nameMetrics, titleText, titleLimit), textX, baseline)
            if (showPreview) {
                canvas.font = previewFont
                val previewLines = previewText.split('\n').take(4)
                var lineY = baseline + nameMetrics.descent + JBUI.scale(4)
                for (line in previewLines) {
                    val addedLine = line.startsWith("+")
                    val removedLine = line.startsWith("-")
                    val blank = line.endsWith("(blank line)")
                    canvas.color = when {
                        addedLine -> Motion.withAlpha(ReviewColors.kindAdded, 0.16f)
                        removedLine -> Motion.withAlpha(ReviewColors.kindDeleted, 0.16f)
                        else -> ReviewColors.badgeFill
                    }
                    val rowH = previewMetrics.height + JBUI.scale(2)
                    canvas.fillRoundRect(rowLeft, lineY, rowWidth, rowH, JBUI.scale(4), JBUI.scale(4))
                    canvas.color = when {
                        blank -> ReviewColors.mutedText
                        addedLine -> ReviewColors.kindAdded
                        removedLine -> ReviewColors.kindDeleted
                        else -> ReviewColors.mutedText
                    }
                    canvas.drawString(clipText(previewMetrics, line, previewLimit), textX, lineY + previewMetrics.ascent)
                    lineY += rowH
                }
            }
            if (hoverRow && actionsOn) {
                paintCornerActions(canvas, RowChrome.cornerBoxes(width))
            }
        } finally {
            canvas.dispose()
        }
    }

    private fun editorFont(): Font {
        val base = EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN)
        return base.deriveFont(JBUI.scale(12).toFloat())
    }
}

/** Thin rounded progress track. [fraction] is 0..1. */
internal class ThinProgress : JPanel() {
    var fraction: Float = 0f

    init {
        isOpaque = false
        preferredSize = Dimension(10, JBUI.scale(6))
        maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(6))
        alignmentX = LEFT_ALIGNMENT
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val bar = JBUI.scale(4)
            val y = (height - bar) / 2
            canvas.color = ReviewColors.barTrack
            canvas.fillRoundRect(0, y, width, bar, bar, bar)
            val filled = (width * fraction.coerceIn(0f, 1f)).toInt()
            if (filled > 0) {
                canvas.color = ReviewColors.barProgress
                canvas.fillRoundRect(0, y, filled.coerceAtLeast(bar), bar, bar, bar)
            }
        } finally {
            canvas.dispose()
        }
    }
}

internal class ProgressRing : JPanel() {
    var fraction: Float = 0f

    init {
        isOpaque = false
        preferredSize = Dimension(JBUI.scale(16), JBUI.scale(16))
        minimumSize = preferredSize
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.stroke = BasicStroke(JBUI.scale(2).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val pad = JBUI.scale(2)
            val size = min(width, height) - pad * 2
            canvas.color = ReviewColors.barTrack
            canvas.drawOval(pad, pad, size, size)
            val sweep = (360f * fraction.coerceIn(0f, 1f)).toInt()
            if (sweep > 0) {
                canvas.color = ReviewColors.barProgress
                canvas.drawArc(pad, pad, size, size, 90, -sweep)
            }
        } finally {
            canvas.dispose()
        }
    }
}

/** Small status dot. [phase] is 0..1 while capture is running and motion is on. */
internal class CaptureDot : JPanel() {
    var active: Boolean = false
    var phase: Float = 1f

    init {
        isOpaque = false
        preferredSize = Dimension(JBUI.scale(12), JBUI.scale(12))
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val size = JBUI.scale(8)
            val x = (width - size) / 2
            val y = (height - size) / 2
            canvas.color = if (active) ReviewColors.captureDot else ReviewColors.idleDot
            if (active) {
                val alpha = Motion.mix(0.35f, 1f, phase.coerceIn(0f, 1f))
                canvas.color = Motion.withAlpha(ReviewColors.captureDot, alpha)
            }
            canvas.fillOval(x, y, size, size)
        } finally {
            canvas.dispose()
        }
    }

    companion object {
        fun pulse(now: Long): Float {
            val cycle = 1400.0
            val angle = (now % cycle.toLong()) / cycle * Math.PI * 2.0
            return (0.5 + 0.5 * sin(angle)).toFloat()
        }
    }
}

internal class HeaderCard : JPanel(BorderLayout()) {
    init {
        isOpaque = false
        border = JBUI.Borders.empty(6, 12, 4, 12)
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = JBUI.scale(14)
            canvas.color = ReviewColors.headerFill
            canvas.fillRoundRect(0, 0, width, height - 1, arc, arc)
            canvas.color = ReviewColors.headerBorder
            canvas.drawRoundRect(0, 0, width - 1, height - 2, arc, arc)
        } finally {
            canvas.dispose()
        }
    }
}

internal class StatusChip : JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(4), 0)) {
    init {
        isOpaque = false
        border = JBUI.Borders.empty(1, 6, 1, 8)
        alignmentY = CENTER_ALIGNMENT
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.color = ReviewColors.chipFill
            canvas.fillRoundRect(0, 0, width - 1, height - 1, height, height)
        } finally {
            canvas.dispose()
        }
    }
}

internal class PillButton(text: String, var emphasized: Boolean) : javax.swing.JButton(text) {
    var quiet: Boolean = false
    private var hover = false

    init {
        isFocusPainted = false
        isContentAreaFilled = false
        isBorderPainted = false
        isOpaque = false
        cursor = java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR)
        font = UIUtil.getLabelFont().deriveFont(Font.PLAIN)
        border = JBUI.Borders.empty(4, 12)
        addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseEntered(event: java.awt.event.MouseEvent) {
                hover = true
                repaint()
            }

            override fun mouseExited(event: java.awt.event.MouseEvent) {
                hover = false
                repaint()
            }
        })
    }

    override fun getPreferredSize(): Dimension {
        if (quiet && text.isNullOrEmpty()) {
            val side = JBUI.scale(22)
            return Dimension(side, side)
        }
        val base = super.getPreferredSize()
        val extra = if (icon != null) JBUI.scale(6) else 0
        val width = if (text == "···") JBUI.scale(32) else base.width + extra
        return Dimension(width, maxOf(base.height, JBUI.scale(28)))
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val arc = JBUI.scale(dev.local.aichangereviewer.editor.ReviewTheme.RADIUS_MD)
            val fill = when {
                quiet && !hover -> null
                !isEnabled -> ReviewColors.badgeFill
                emphasized && hover -> ReviewColors.acceptFillHover
                emphasized -> ReviewColors.acceptFill
                hover -> ReviewColors.rejectFillHover
                else -> ReviewColors.rejectFill
            }
            if (fill != null) {
                canvas.color = fill
                canvas.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
                if (!quiet) {
                    canvas.color = ReviewColors.pillBorder
                    canvas.drawRoundRect(0, 0, width - 2, height - 2, arc, arc)
                }
            }
            canvas.font = font
            canvas.color = when {
                emphasized -> ReviewColors.acceptText
                else -> ReviewColors.rejectText
            }
            val label = text.orEmpty()
            val metrics = canvas.fontMetrics
            var textX = (width - metrics.stringWidth(label)) / 2
            if (icon != null && label.isEmpty()) {
                icon.paintIcon(this, canvas, (width - icon.iconWidth) / 2, (height - icon.iconHeight) / 2)
            } else if (icon != null && label.isNotEmpty()) {
                val iconX = JBUI.scale(10)
                icon.paintIcon(this, canvas, iconX, (height - icon.iconHeight) / 2)
                textX = iconX + icon.iconWidth + JBUI.scale(6)
            }
            val textY = (height - metrics.height) / 2 + metrics.ascent
            canvas.drawString(label, textX, textY)
        } finally {
            canvas.dispose()
        }
    }
}

private fun paintCornerActions(canvas: Graphics2D, boxes: List<ActionBox>) {
    canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    for (box in boxes) {
        val accept = box.action == RowAction.ACCEPT
        canvas.color = ReviewColors.badgeFill
        canvas.fillRoundRect(box.x, box.y, box.width, box.height, box.height, box.height)
        canvas.color = if (accept) ReviewColors.kindAdded else ReviewColors.kindDeleted
        canvas.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val midX = box.x + box.width / 2
        val midY = box.y + box.height / 2
        if (accept) {
            canvas.drawLine(midX - JBUI.scale(4), midY, midX - JBUI.scale(1), midY + JBUI.scale(3))
            canvas.drawLine(midX - JBUI.scale(1), midY + JBUI.scale(3), midX + JBUI.scale(4), midY - JBUI.scale(3))
        } else {
            val arm = JBUI.scale(3)
            canvas.drawLine(midX - arm, midY - arm, midX + arm, midY + arm)
            canvas.drawLine(midX + arm, midY - arm, midX - arm, midY + arm)
        }
    }
}

private fun paintKindBadge(canvas: Graphics2D, x: Int, baseline: Int, letter: String, color: java.awt.Color) {
    canvas.font = ReviewTheme.meta().deriveFont(Font.BOLD)
    val metrics = canvas.fontMetrics
    val padX = JBUI.scale(5)
    val badgeW = metrics.stringWidth(letter) + padX * 2
    val badgeH = JBUI.scale(16)
    val y = baseline - metrics.ascent + (metrics.height - badgeH) / 2
    canvas.color = Motion.withAlpha(color, 0.16f)
    canvas.fillRoundRect(x, y, badgeW, badgeH, badgeH, badgeH)
    canvas.color = color
    canvas.drawString(letter, x + padX, y + (badgeH - metrics.height) / 2 + metrics.ascent)
}

private fun paintDiffStat(canvas: Graphics2D, rightEdge: Int, cellHeight: Int, stat: String) {
    val parts = stat.split(' ').filter { it.isNotEmpty() }
    if (parts.isEmpty()) {
        return
    }
    canvas.font = ReviewTheme.meta()
    val metrics = canvas.fontMetrics
    val gap = JBUI.scale(ReviewTheme.SPACE_SM)
    val total = parts.sumOf { metrics.stringWidth(it) } + gap * (parts.size - 1)
    var x = rightEdge - total
    val y = (cellHeight - metrics.height) / 2 + metrics.ascent
    for (part in parts) {
        canvas.color = if (part.startsWith("+")) ReviewColors.kindAdded else ReviewColors.kindDeleted
        canvas.drawString(part, x, y)
        x += metrics.stringWidth(part) + gap
    }
}

private fun paintRowActions(canvas: Graphics2D, boxes: List<ActionBox>) {
    canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    canvas.font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D - 1f)
    val metrics = canvas.fontMetrics
    for (box in boxes) {
        val primary = box.action == RowAction.ACCEPT
        canvas.color = if (primary) ReviewColors.acceptFill else ReviewColors.rejectFill
        val arc = JBUI.scale(ReviewTheme.RADIUS_SM)
        canvas.fillRoundRect(box.x, box.y, box.width, box.height, arc, arc)
        canvas.color = ReviewColors.pillBorder
        canvas.drawRoundRect(box.x, box.y, box.width - 1, box.height - 1, arc, arc)
        if (box.action == RowAction.DIFF) {
            canvas.color = ReviewColors.ghostText
            canvas.stroke = BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val midX = box.x + box.width / 2
            val midY = box.y + box.height / 2
            canvas.drawLine(midX - JBUI.scale(4), midY - JBUI.scale(2), midX + JBUI.scale(3), midY - JBUI.scale(2))
            canvas.drawLine(midX - JBUI.scale(3), midY + JBUI.scale(2), midX + JBUI.scale(4), midY + JBUI.scale(2))
        } else {
            val label = if (primary) "Accept" else "Reject"
            canvas.color = if (primary) ReviewColors.acceptText else ReviewColors.rejectText
            val textX = box.x + (box.width - metrics.stringWidth(label)) / 2
            val textY = box.y + (box.height - metrics.height) / 2 + metrics.ascent
            canvas.drawString(label, textX, textY)
        }
    }
}

private fun drawBadge(canvas: Graphics2D, cellWidth: Int, cellHeight: Int, text: String) {
    canvas.font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, (UIUtil.getLabelFont().size2D - 1f).coerceAtLeast(10f))
    val metrics = canvas.fontMetrics
    val padX = JBUI.scale(7)
    val badgeW = metrics.stringWidth(text) + padX * 2
    val badgeH = JBUI.scale(18)
    val badgeX = cellWidth - badgeW - JBUI.scale(10)
    val badgeY = (cellHeight - badgeH) / 2
    canvas.color = ReviewColors.badgeFill
    canvas.fillRoundRect(badgeX, badgeY, badgeW, badgeH, badgeH, badgeH)
    canvas.color = ReviewColors.badgeText
    canvas.drawString(text, badgeX + padX, badgeY + (badgeH - metrics.height) / 2 + metrics.ascent)
}

private fun drawStatusMark(canvas: Graphics2D, centerX: Int, centerY: Int, mode: String, color: java.awt.Color) {
    when (mode) {
        "ACCEPTED" -> {
            canvas.color = ReviewColors.kindAdded
            canvas.stroke = BasicStroke(JBUI.scale(2).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            val x0 = centerX - JBUI.scale(4)
            val y0 = centerY
            canvas.drawLine(x0, y0, x0 + JBUI.scale(3), y0 + JBUI.scale(3))
            canvas.drawLine(x0 + JBUI.scale(3), y0 + JBUI.scale(3), x0 + JBUI.scale(8), y0 - JBUI.scale(3))
        }
        "REJECTED" -> {
            canvas.color = ReviewColors.kindDeleted
            canvas.font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, JBUI.scale(12).toFloat())
            canvas.drawString("↺", centerX - JBUI.scale(5), centerY + canvas.fontMetrics.ascent / 2)
        }
        else -> {
            val size = JBUI.scale(8)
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

/** Left-aligned pills that wrap inside a narrow tool window instead of stretching. */
internal class WrapLayout : java.awt.LayoutManager {
    override fun addLayoutComponent(name: String?, comp: Component?) = Unit

    override fun removeLayoutComponent(comp: Component?) = Unit

    override fun preferredLayoutSize(parent: java.awt.Container): Dimension {
        val width = if (parent.width > 0) parent.width else Int.MAX_VALUE / 4
        return arrange(parent, width, apply = false)
    }

    override fun minimumLayoutSize(parent: java.awt.Container): Dimension = preferredLayoutSize(parent)

    override fun layoutContainer(parent: java.awt.Container) {
        arrange(parent, parent.width.coerceAtLeast(1), apply = true)
    }

    private fun arrange(parent: java.awt.Container, width: Int, apply: Boolean): Dimension {
        val gap = JBUI.scale(8)
        val rowGap = JBUI.scale(6)
        var x = 0
        var y = 0
        var rowHeight = 0
        var used = 0
        for (child in parent.components) {
            if (!child.isVisible) {
                continue
            }
            val size = child.preferredSize
            if (x > 0 && x + size.width > width) {
                x = 0
                y += rowHeight + rowGap
                rowHeight = 0
            }
            if (apply) {
                child.setBounds(x, y, size.width, size.height)
            }
            x += size.width + gap
            rowHeight = maxOf(rowHeight, size.height)
            used = maxOf(used, x)
        }
        val resultWidth = if (width > parent.width && parent.width > 0) parent.width else used.coerceAtLeast(1)
        return Dimension(if (parent.width > 0 && !apply) parent.width else resultWidth, (y + rowHeight).coerceAtLeast(1))
    }
}

/** One row in the tool window: a file card, or a hunk nested under the open file. */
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

private enum class CardEdge { CLOSED, OPEN_TOP, MIDDLE, CLOSE_BOTTOM }

private fun paintChevron(canvas: Graphics2D, amount: Float, height: Int) {
    val copy = canvas.create() as Graphics2D
    try {
        copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        copy.translate(JBUI.scale(13), height / 2)
        // 0 points right (collapsed). 90 degrees counter-clockwise points down (expanded).
        copy.rotate(Math.toRadians(amount.coerceIn(0f, 1f) * 90.0))
        copy.color = ReviewColors.mutedText
        copy.stroke = BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        val arm = JBUI.scale(4).toFloat()
        val back = (-arm / 2).toInt()
        val tip = (arm / 2).toInt()
        copy.drawLine(back, (-arm).toInt(), tip, 0)
        copy.drawLine(tip, 0, back, arm.toInt())
    } finally {
        copy.dispose()
    }
}

/**
 * One file card. Hunk rows continue the same fill: the file row keeps the top
 * corners, middle hunks are square, and the last hunk closes the bottom.
 */
private fun paintSharedCard(
    canvas: Graphics2D,
    width: Int,
    height: Int,
    edge: CardEdge,
    wash: java.awt.Color?,
) {
    val insetX = JBUI.scale(6)
    val arc = JBUI.scale(ReviewTheme.RADIUS_LG)
    val x = insetX
    val w = (width - insetX * 2).coerceAtLeast(1)
    val topGap = if (edge == CardEdge.CLOSED || edge == CardEdge.OPEN_TOP) JBUI.scale(3) else 0
    val bottomGap = if (edge == CardEdge.CLOSED || edge == CardEdge.CLOSE_BOTTOM) JBUI.scale(3) else 0
    val y = topGap
    val h = (height - topGap - bottomGap).coerceAtLeast(1)
    val previous = canvas.clip
    canvas.clipRect(0, 0, width, height)
    fun shape() {
        when (edge) {
            CardEdge.CLOSED -> canvas.fillRoundRect(x, y, w, h, arc, arc)
            CardEdge.OPEN_TOP -> canvas.fillRoundRect(x, y, w, h + arc, arc, arc)
            CardEdge.MIDDLE -> canvas.fillRect(x, 0, w, height)
            CardEdge.CLOSE_BOTTOM -> canvas.fillRoundRect(x, y - arc, w, h + arc, arc, arc)
        }
    }
    canvas.color = ReviewColors.cardFill
    shape()
    if (wash != null) {
        // Keep the tint inside the stroke so it cannot paint past the card.
        val inner = 2
        val saved = canvas.clip
        canvas.clipRect(x + inner, 0, (w - inner * 2).coerceAtLeast(1), height)
        canvas.color = wash
        when (edge) {
            CardEdge.CLOSE_BOTTOM -> canvas.fillRoundRect(x, y - arc, w, h + arc, arc, arc)
            CardEdge.CLOSED -> canvas.fillRoundRect(x, y, w, h, arc, arc)
            else -> canvas.fillRect(x, 0, w, height)
        }
        canvas.clip = saved
    }
    canvas.color = ReviewColors.cardLine
    val borderHint = canvas.getRenderingHint(RenderingHints.KEY_ANTIALIASING)
    if (edge == CardEdge.MIDDLE) {
        canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF)
    }
    when (edge) {
        CardEdge.CLOSED -> canvas.drawRoundRect(x, y, w, h, arc, arc)
        CardEdge.OPEN_TOP -> canvas.drawRoundRect(x, y, w, h + arc, arc, arc)
        CardEdge.MIDDLE -> {
            canvas.drawLine(x, 0, x, height)
            canvas.drawLine(x + w - 1, 0, x + w - 1, height)
        }
        CardEdge.CLOSE_BOTTOM -> canvas.drawRoundRect(x, y - arc, w, h + arc, arc, arc)
    }
    canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, borderHint)
    canvas.clip = previous
}
