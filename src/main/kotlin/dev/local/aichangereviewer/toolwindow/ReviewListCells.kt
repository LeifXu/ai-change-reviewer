package dev.local.aichangereviewer.toolwindow

import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.local.aichangereviewer.editor.Motion
import dev.local.aichangereviewer.editor.ReviewColors
import dev.local.aichangereviewer.session.HunkKind
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import kotlin.math.sin

/**
 * File row. The list model string stays `path  KIND  N hunks, M pending` so tests
 * keep reading it. This renderer only changes how that string is drawn.
 */
internal class FileChangeRenderer : JPanel(BorderLayout()), ListCellRenderer<String> {
    private val iconLabel = JBLabel()
    private val nameLabel = JBLabel()
    private val pathLabel = JBLabel()
    private val badge = BadgeLabel()

    init {
        isOpaque = true
        border = JBUI.Borders.empty(4, 8)
        val text = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0))
        text.isOpaque = false
        text.add(iconLabel)
        text.add(nameLabel)
        text.add(pathLabel)
        add(text, BorderLayout.CENTER)
        add(badge, BorderLayout.EAST)
        pathLabel.foreground = ReviewColors.mutedText
    }

    override fun getListCellRendererComponent(
        list: JList<out String>,
        value: String,
        index: Int,
        selected: Boolean,
        cellHasFocus: Boolean,
    ): Component {
        val parsed = parse(value.orEmpty())
        val fileName = parsed.name.substringAfterLast('/')
        iconLabel.icon = runCatching {
            FileTypeManager.getInstance().getFileTypeByFileName(fileName).icon
        }.getOrNull()
        nameLabel.text = fileName
        val parent = parsed.name.substringBeforeLast('/', "")
        pathLabel.text = if (parent.isEmpty()) parsed.kind else "$parent  ${parsed.kind}"
        badge.text = parsed.badge
        val backgroundColor = if (selected) UIUtil.getListSelectionBackground(true) else UIUtil.getListBackground()
        val foregroundColor = if (selected) UIUtil.getListSelectionForeground(true) else UIUtil.getListForeground()
        background = backgroundColor
        nameLabel.foreground = foregroundColor
        pathLabel.foreground = if (selected) foregroundColor else ReviewColors.mutedText
        badge.foreground = if (selected) foregroundColor else ReviewColors.badgeText
        return this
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
    private val swatch = KindSwatch()
    private val text = JBLabel()
    private val badge = BadgeLabel()

    init {
        isOpaque = true
        border = JBUI.Borders.empty(3, 8)
        val row = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0))
        row.isOpaque = false
        row.add(swatch)
        row.add(text)
        add(row, BorderLayout.CENTER)
        add(badge, BorderLayout.EAST)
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
        swatch.kind = parts.getOrNull(1).orEmpty()
        val status = parts.getOrNull(2).orEmpty()
        val preview = parts.drop(3).joinToString("  ")
        val line = parts.firstOrNull().orEmpty()
        text.text = if (preview.isEmpty()) raw else "$line  $preview"
        badge.text = status.ifEmpty { "" }
        background = if (selected) UIUtil.getListSelectionBackground(true) else UIUtil.getListBackground()
        text.foreground = if (selected) UIUtil.getListSelectionForeground(true) else UIUtil.getListForeground()
        badge.foreground = if (selected) text.foreground else ReviewColors.badgeText
        return this
    }
}

internal class BadgeLabel : JBLabel() {
    init {
        border = JBUI.Borders.empty(1, 8)
        isOpaque = false
    }

    override fun getPreferredSize(): Dimension {
        val base = super.getPreferredSize()
        return Dimension(base.width, maxOf(base.height, JBUI.scale(18)))
    }

    override fun paintComponent(graphics: Graphics) {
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

internal class KindSwatch : JPanel() {
    var kind: String = ""

    init {
        isOpaque = false
        preferredSize = Dimension(JBUI.scale(8), JBUI.scale(8))
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.color = when (kind) {
                HunkKind.ADDED.name -> ReviewColors.captureDot
                HunkKind.DELETED.name -> ReviewColors.rejectTextHover
                else -> ReviewColors.unsavedDot
            }
            val size = JBUI.scale(8)
            canvas.fillOval(0, (height - size) / 2, size, size)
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
            val height = JBUI.scale(3)
            val y = (getHeight() - height) / 2
            val arc = height
            canvas.color = ReviewColors.barTrack
            canvas.fillRoundRect(0, y, width, height, arc, arc)
            val filled = (width * fraction.coerceIn(0f, 1f)).toInt()
            if (filled > 0) {
                canvas.color = ReviewColors.barProgress
                canvas.fillRoundRect(0, y, filled.coerceAtLeast(height), height, arc, arc)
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
