package dev.local.aichangereviewer.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.UnknownFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.local.aichangereviewer.editor.Motion
import dev.local.aichangereviewer.editor.ReviewColors
import dev.local.aichangereviewer.session.HunkKind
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
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import kotlin.math.min
import kotlin.math.sin

internal const val HOVER_INDEX: String = "ai.change.reviewer.hover"
internal const val ROW_ALPHA: String = "ai.change.reviewer.alpha"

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
 * keep reading it. This renderer only changes how that string is drawn.
 */
internal class FileChangeRenderer(private val project: Project) : JPanel(BorderLayout()), ListCellRenderer<String> {
    private val iconLabel = JBLabel()
    private val nameLabel = JBLabel()
    private val pathLabel = JBLabel()
    private val kindLabel = JBLabel()
    private val badge = BadgeLabel()
    private var selectedRow = false
    private var hoverRow = false
    private var actionsOn = false
    private var dim = 1f

    init {
        isOpaque = false
        border = JBUI.Borders.empty(4, 8, 4, 8)
        val text = JPanel()
        text.layout = BoxLayout(text, BoxLayout.Y_AXIS)
        text.isOpaque = false
        text.alignmentX = LEFT_ALIGNMENT
        val title = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0))
        title.isOpaque = false
        title.alignmentX = LEFT_ALIGNMENT
        iconLabel.alignmentY = 0.5f
        nameLabel.font = UIUtil.getLabelFont().deriveFont(Font.PLAIN)
        title.add(iconLabel)
        title.add(nameLabel)
        title.add(kindLabel)
        text.add(title)
        text.add(pathLabel)
        add(text, BorderLayout.CENTER)
        add(badge, BorderLayout.EAST)
        pathLabel.foreground = ReviewColors.mutedText
        pathLabel.font = UIUtil.getLabelFont().deriveFont(UIUtil.getLabelFont().size2D - 1f)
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
        val fileName = current.substringAfterLast('/')
        iconLabel.icon = runCatching { FileIcons.resolve(project, parsed.name) }.getOrNull()
            ?: AllIcons.FileTypes.Any_type
        nameLabel.text = fileName
        val parent = current.substringBeforeLast('/', "")
        pathLabel.text = when {
            parsed.name.contains(" -> ") -> parsed.name.substringBeforeLast(" -> ").trim()
            parent.isNotEmpty() -> parent
            else -> " "
        }
        kindLabel.text = kindLetter(parsed.kind)
        kindLabel.foreground = kindColor(parsed.kind)
        val pending = parsed.badge.substringBefore('/').toIntOrNull() ?: 0
        badge.text = if (pending > 0) pending.toString() else ""
        badge.isVisible = pending > 0
        actionsOn = pending > 0
        hoverRow = list.getClientProperty(HOVER_INDEX) == index
        selectedRow = selected
        dim = rowAlpha(list, index)
        badge.isVisible = pending > 0 && !hoverRow
        val reserve = if (hoverRow && actionsOn) RowChrome.reserve(includeDiff = true) else JBUI.scale(8)
        border = JBUI.Borders.empty(4, 8, 4, reserve)
        val foregroundColor = UIUtil.getListForeground()
        nameLabel.foreground = foregroundColor
        pathLabel.foreground = ReviewColors.mutedText
        return this
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            paintRowBackground(canvas, width, height, selectedRow, hoverRow)
        } finally {
            canvas.dispose()
        }
    }

    override fun paint(graphics: Graphics) {
        if (dim >= 0.99f) {
            super.paint(graphics)
            return
        }
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, dim.coerceIn(0.2f, 1f))
            super.paint(canvas)
        } finally {
            canvas.dispose()
        }
    }

    override fun paintChildren(graphics: Graphics) {
        super.paintChildren(graphics)
        if (!hoverRow || !actionsOn) {
            return
        }
        val canvas = graphics.create() as Graphics2D
        try {
            paintRowActions(canvas, RowChrome.boxes(width, height, includeDiff = true))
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

internal class HunkRenderer : JPanel(BorderLayout()), ListCellRenderer<String> {
    private val mark = StatusMark()
    private val title = JBLabel()
    private val preview = JBLabel()
    private var selectedRow = false
    private var hoverRow = false
    private var actionsOn = false
    private var dim = 1f

    init {
        isOpaque = false
        border = JBUI.Borders.empty(4, 10, 4, 8)
        val text = JPanel()
        text.layout = BoxLayout(text, BoxLayout.Y_AXIS)
        text.isOpaque = false
        val titleRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0))
        titleRow.isOpaque = false
        titleRow.alignmentX = LEFT_ALIGNMENT
        titleRow.add(mark)
        titleRow.add(title)
        text.add(titleRow)
        preview.alignmentX = LEFT_ALIGNMENT
        preview.border = JBUI.Borders.emptyLeft(JBUI.scale(20))
        text.add(preview)
        add(text, BorderLayout.CENTER)
        title.font = UIUtil.getLabelFont().deriveFont(Font.PLAIN)
    }

    override fun getListCellRendererComponent(
        list: JList<out String>,
        value: String,
        index: Int,
        selected: Boolean,
        cellHasFocus: Boolean,
    ): Component {
        val raw = value.orEmpty()
        val parts = raw.split("  ")
        val kind = parts.getOrNull(1).orEmpty()
        val status = parts.getOrNull(2).orEmpty()
        val line = prettyLine(parts.firstOrNull().orEmpty())
        val kindName = prettyKind(kind)
        title.text = if (kindName.isEmpty()) line else "$line · $kindName"
        preview.text = parts.drop(3).joinToString("  ")
        preview.font = editorFont()
        preview.foreground = ReviewColors.mutedText
        mark.mode = status.ifEmpty { "PENDING" }
        mark.color = kindColor(kind)
        actionsOn = status == "PENDING" || status.isEmpty()
        hoverRow = list.getClientProperty(HOVER_INDEX) == index
        selectedRow = selected
        dim = if (status == "ACCEPTED" || status == "REJECTED") rowAlpha(list, index).coerceAtMost(0.72f) else rowAlpha(list, index)
        title.foreground = if (status == "PENDING" || status.isEmpty()) UIUtil.getListForeground() else ReviewColors.mutedText
        val reserve = if (hoverRow && actionsOn) RowChrome.reserve(includeDiff = false) else JBUI.scale(8)
        border = JBUI.Borders.empty(4, 10, 4, reserve)
        return this
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            paintRowBackground(canvas, width, height, selectedRow, hoverRow)
        } finally {
            canvas.dispose()
        }
    }

    override fun paint(graphics: Graphics) {
        if (dim >= 0.99f) {
            super.paint(graphics)
            return
        }
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, dim.coerceIn(0.35f, 1f))
            super.paint(canvas)
        } finally {
            canvas.dispose()
        }
    }

    override fun paintChildren(graphics: Graphics) {
        super.paintChildren(graphics)
        if (!hoverRow || !actionsOn) {
            return
        }
        val canvas = graphics.create() as Graphics2D
        try {
            paintRowActions(canvas, RowChrome.boxes(width, height, includeDiff = false))
        } finally {
            canvas.dispose()
        }
    }

    private fun editorFont(): Font {
        val base = EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN)
        return base.deriveFont(JBUI.scale(12).toFloat())
    }
}

internal class BadgeLabel : JBLabel() {
    init {
        border = JBUI.Borders.empty(1, 7)
        isOpaque = false
        font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D - 1f)
    }

    override fun getPreferredSize(): Dimension {
        val base = super.getPreferredSize()
        return Dimension(base.width, maxOf(base.height, JBUI.scale(18)))
    }

    override fun paintComponent(graphics: Graphics) {
        if (text.isNullOrEmpty()) {
            return
        }
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.color = ReviewColors.badgeFill
            canvas.fillRoundRect(0, 0, width - 1, height - 1, height, height)
        } finally {
            canvas.dispose()
        }
        super.paintComponent(graphics)
    }
}

internal class StatusMark : JPanel() {
    var mode: String = "PENDING"
    var color: java.awt.Color = ReviewColors.kindModified

    init {
        isOpaque = false
        preferredSize = Dimension(JBUI.scale(14), JBUI.scale(14))
        minimumSize = preferredSize
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val size = JBUI.scale(8)
            val x = (width - size) / 2
            val y = (height - size) / 2
            when (mode) {
                "ACCEPTED" -> {
                    canvas.color = ReviewColors.kindAdded
                    canvas.stroke = BasicStroke(JBUI.scale(2).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    val x0 = JBUI.scale(3)
                    val y0 = height / 2
                    canvas.drawLine(x0, y0, x0 + JBUI.scale(3), y0 + JBUI.scale(3))
                    canvas.drawLine(x0 + JBUI.scale(3), y0 + JBUI.scale(3), x0 + JBUI.scale(8), y0 - JBUI.scale(3))
                }
                "REJECTED" -> {
                    canvas.color = ReviewColors.kindDeleted
                    canvas.font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, JBUI.scale(12).toFloat())
                    canvas.drawString("↺", 0, canvas.fontMetrics.ascent)
                }
                else -> {
                    canvas.color = color
                    canvas.fillOval(x, y, size, size)
                }
            }
        } finally {
            canvas.dispose()
        }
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
            val bar = JBUI.scale(3)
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
        border = JBUI.Borders.empty(10, 12, 10, 12)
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

internal class StatusChip : JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)) {
    init {
        isOpaque = false
        border = JBUI.Borders.empty(3, 8, 3, 10)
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
            val arc = height
            val fill = when {
                !isEnabled -> ReviewColors.badgeFill
                emphasized && hover -> ReviewColors.acceptFillHover
                emphasized -> ReviewColors.acceptFill
                hover -> ReviewColors.rejectFillHover
                else -> ReviewColors.rejectFill
            }
            canvas.color = fill
            canvas.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
            canvas.color = ReviewColors.pillBorder
            canvas.drawRoundRect(0, 0, width - 2, height - 2, arc, arc)
            canvas.font = font
            canvas.color = when {
                emphasized -> ReviewColors.acceptText
                else -> ReviewColors.rejectText
            }
            val label = text.orEmpty()
            val metrics = canvas.fontMetrics
            var textX = (width - metrics.stringWidth(label)) / 2
            if (icon != null && label.isNotEmpty()) {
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

private fun paintRowBackground(canvas: Graphics2D, width: Int, height: Int, selected: Boolean, hover: Boolean) {
    if (!selected && !hover) {
        return
    }
    canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    val insetX = JBUI.scale(4)
    val insetY = JBUI.scale(2)
    val arc = JBUI.scale(10)
    canvas.color = if (selected) ReviewColors.rowSelection else ReviewColors.rowHover
    canvas.fillRoundRect(insetX, insetY, (width - insetX * 2).coerceAtLeast(1), (height - insetY * 2).coerceAtLeast(1), arc, arc)
}

private fun paintRowActions(canvas: Graphics2D, boxes: List<ActionBox>) {
    canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    canvas.font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D - 1f)
    val metrics = canvas.fontMetrics
    for (box in boxes) {
        val primary = box.action == RowAction.ACCEPT
        canvas.color = if (primary) ReviewColors.acceptFill else ReviewColors.rejectFill
        val arc = box.height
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
