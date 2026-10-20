package dev.local.aichangereviewer.editor

import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.HyperlinkLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ReviewSessionService
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.util.function.Function
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.Timer

/**
 * Editor banner with pending-hunk progress and file-level review actions.
 *
 * Progress is the caret's position among pending hunks (`Review 2/5`), not the
 * tool window's reviewed/total ledger. Reject still edits only the Document;
 * when that document is unsaved the banner says so.
 *
 * The text goes through [EditorNotificationPanel.text] so the platform's
 * notification insets keep the whole caption on screen.
 */
class ReviewEditorBannerProvider : EditorNotificationProvider {
    override fun collectNotificationData(
        project: Project,
        file: VirtualFile,
    ): Function<FileEditor, JComponent?> {
        return Function { editor -> banner(project, file, editor) }
    }

    companion object {
        const val PROGRESS_NAME: String = "ai.change.reviewer.progress"

        fun banner(project: Project, file: VirtualFile, editor: FileEditor): JComponent? {
            if (project.isDisposed) {
                return null
            }
            val service = project.service<ReviewSessionService>()
            if (service.state != CaptureState.CAPTURING) {
                return null
            }
            val change = service.changes.firstOrNull { it.path == file.path && it.hunks.isNotEmpty() }
                ?: return null
            val textEditor = editor as? TextEditor
            val offset = textEditor?.editor?.caretModel?.offset ?: 0
            val progress = ReviewNavigator.progressLabel(project, file.path, offset)
            val document = textEditor?.editor?.document
                ?: FileDocumentManager.getInstance().getDocument(file)
            val unsaved = document != null && FileDocumentManager.getInstance().isDocumentUnsaved(document)
            return ReviewBannerPanel(project, file.path, progress, unsaved, change.hunks.isNotEmpty())
        }
    }
}

internal class ReviewBannerPanel(
    private val project: Project,
    path: String,
    progress: String,
    private val unsaved: Boolean,
    filePending: Boolean,
) : EditorNotificationPanel(Status.Info) {
    private val fraction = BannerMath.fraction(progress)
    private var shownFraction = fraction
    private val barTimer = Timer(Motion.FRAME_MS) { stepBar() }

    init {
        text(caption(progress, unsaved))
        noIcon()
        myTextLabel.name = ReviewEditorBannerProvider.PROGRESS_NAME
        myTextLabel.foreground = ReviewColors.captionText
        val accessible = accessibleCaption(progress, unsaved)
        myTextLabel.accessibleContext.accessibleName = accessible
        myTextLabel.toolTipText = if (unsaved) "Not saved" else null
        toolTipText = if (unsaved) "Not saved" else null
        installCaptionLayout()
        myLinksPanel.add(PillLink("Accept file", PillTone.PRIMARY, filePending) {
            ReviewOperations.acceptFile(project, path)
        })
        myLinksPanel.add(PillLink("Reject file", PillTone.NEUTRAL, filePending) {
            ReviewOperations.rejectFile(project, path)
        })
        val navigation = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0))
        navigation.isOpaque = false
        navigation.border = JBUI.Borders.emptyLeft(10)
        navigation.add(PillLink("Previous", PillTone.SEGMENT_FIRST, true) { ReviewOperations.previous(project) })
        navigation.add(PillLink("Next", PillTone.SEGMENT_LAST, true) { ReviewOperations.next(project) })
        myLinksPanel.add(navigation)
        (myLinksPanel.layout as? FlowLayout)?.hgap = JBUI.scale(8)
        barTimer.isRepeats = true
        applyChrome()
    }

    override fun updateUI() {
        super.updateUI()
        applyChrome()
    }

    override fun addNotify() {
        super.addNotify()
        if (MotionGate.active(project) && shownFraction < fraction) {
            shownFraction = 0f
            barTimer.start()
        }
    }

    override fun removeNotify() {
        barTimer.stop()
        super.removeNotify()
    }

    override fun getPreferredSize(): Dimension {
        val labelComponent = myTextLabel
        val linksComponent = myLinksPanel
        if (labelComponent == null || linksComponent == null) {
            return super.getPreferredSize()
        }
        val label = labelComponent.preferredSize
        val links = linksComponent.preferredSize
        val gap = JBUI.scale(8)
        val width = insets.left + insets.right + label.width + gap + links.width
        val height = insets.top + insets.bottom + label.height + JBUI.scale(6) + links.height
        return Dimension(width, height)
    }

    override fun doLayout() {
        super.doLayout()
        val label = myTextLabel ?: return
        val holder = label.parent ?: return
        if (holder == this) {
            return
        }
        val contentWidth = (width - insets.left - insets.right).coerceAtLeast(1)
        val contentHeight = (height - insets.top - insets.bottom).coerceAtLeast(1)
        holder.setBounds(insets.left, insets.top, contentWidth, contentHeight)
        holder.doLayout()
    }

    override fun getBackground(): java.awt.Color {
        return UIUtil.getPanelBackground()
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = JBUI.scale(16)
            val inset = JBUI.scale(4)
            canvas.color = ReviewColors.barBorder
            canvas.fillRoundRect(inset, inset + JBUI.scale(1), width - inset * 2, height - inset * 2, arc, arc)
            canvas.color = ReviewColors.barFill
            canvas.fillRoundRect(inset, inset, width - inset * 2, height - inset * 2 - JBUI.scale(1), arc, arc)
            val label = myTextLabel
            if (label != null && label.width > 0) {
                val holderX = label.parent?.takeIf { it != this }?.x ?: 0
                val holderY = label.parent?.takeIf { it != this }?.y ?: 0
                val pillX = holderX + label.x - JBUI.scale(8)
                val pillH = (label.height - JBUI.scale(2)).coerceAtLeast(JBUI.scale(18))
                val pillY = holderY + label.y + (label.height - pillH) / 2
                val pillW = label.width + JBUI.scale(16)
                canvas.color = ReviewColors.chipFill
                canvas.fillRoundRect(pillX, pillY, pillW, pillH, pillH, pillH)
            }
            val trackHeight = JBUI.scale(3)
            val trackY = height - inset - trackHeight - JBUI.scale(3)
            val trackX = JBUI.scale(16)
            val trackWidth = (width - trackX * 2).coerceAtLeast(1)
            canvas.color = ReviewColors.barTrack
            canvas.fillRoundRect(trackX, trackY, trackWidth, trackHeight, trackHeight, trackHeight)
            val filled = (trackWidth * shownFraction.coerceIn(0f, 1f)).toInt()
            if (filled > 0) {
                canvas.color = ReviewColors.barProgress
                canvas.fillRoundRect(trackX, trackY, filled.coerceAtMost(trackWidth), trackHeight, trackHeight, trackHeight)
            }
        } finally {
            canvas.dispose()
        }
    }

    override fun paintChildren(graphics: Graphics) {
        super.paintChildren(graphics)
        if (!unsaved) {
            return
        }
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val diameter = JBUI.scale(7)
            val anchorX = (myTextLabel.parent?.takeIf { it != this }?.x ?: 0) + myTextLabel.x
            val anchorY = (myTextLabel.parent?.takeIf { it != this }?.y ?: 0) + myTextLabel.y
            val x = (anchorX - diameter - JBUI.scale(4)).coerceAtLeast(JBUI.scale(6))
            val y = anchorY + (myTextLabel.height - diameter) / 2
            canvas.color = ReviewColors.unsavedDot
            canvas.fillOval(x, y, diameter, diameter)
        } finally {
            canvas.dispose()
        }
    }

    private fun installCaptionLayout() {
        val holder = myTextLabel.parent as? JComponent ?: return
        val caption = myTextLabel
        holder.layout = object : java.awt.LayoutManager {
            override fun addLayoutComponent(name: String?, comp: java.awt.Component?) = Unit

            override fun removeLayoutComponent(comp: java.awt.Component?) = Unit

            override fun preferredLayoutSize(parent: java.awt.Container): Dimension = caption.preferredSize

            override fun minimumLayoutSize(parent: java.awt.Container): Dimension = Dimension(0, 0)

            override fun layoutContainer(parent: java.awt.Container) {
                val links = myLinksPanel
                val captionSize = caption.preferredSize
                val linksSize = links?.preferredSize ?: Dimension(0, 0)
                val gap = JBUI.scale(8)
                var icon = 0
                for (child in parent.components) {
                    if (child == caption || child == links || !child.isVisible) {
                        continue
                    }
                    val size = child.preferredSize
                    child.setBounds(icon, 0, size.width, captionSize.height)
                    icon += size.width + JBUI.scale(4)
                }
                val sideBySide = icon + captionSize.width + gap + linksSize.width <= parent.width
                if (sideBySide) {
                    val row = parent.height.coerceAtLeast(captionSize.height)
                    caption.setBounds(icon, 0, captionSize.width, row)
                    links?.setBounds(parent.width - linksSize.width, 0, linksSize.width, row)
                } else {
                    val captionWidth = (parent.width - icon).coerceAtLeast(captionSize.width)
                    caption.setBounds(icon, 0, captionWidth, captionSize.height)
                    links?.setBounds(
                        0,
                        captionSize.height + JBUI.scale(4),
                        minOf(linksSize.width, parent.width),
                        linksSize.height,
                    )
                }
            }
        }
    }

    private fun applyChrome() {
        isOpaque = false
        border = JBUI.Borders.empty(8, 16, 12, 14)
    }

    private fun stepBar() {
        val step = 16f / Motion.ENTER_MS
        shownFraction = (shownFraction + (fraction - shownFraction).coerceAtMost(step * 2f)).coerceAtMost(fraction)
        if (shownFraction >= fraction - 0.01f) {
            shownFraction = fraction
            barTimer.stop()
        }
        repaint()
    }

    companion object {
        fun caption(progress: String, unsaved: Boolean = false): String {
            return "Review $progress"
        }

        fun accessibleCaption(progress: String, unsaved: Boolean): String {
            val shown = caption(progress)
            return if (unsaved) "$shown, not saved" else shown
        }
    }
}

internal enum class PillTone {
    PRIMARY,
    NEUTRAL,
    SEGMENT_FIRST,
    SEGMENT_LAST,
}

/**
 * Hyperlink used by the editor banner so existing tests can still [HyperlinkLabel.doClick].
 * The paint is a capsule; Accept file is the primary action.
 */
internal class PillLink(
    text: String,
    private val tone: PillTone,
    enabled: Boolean,
    private val run: () -> Unit,
) : HyperlinkLabel(text) {
    private var hover = 0f
    private var hoverTarget = 0f
    private val hoverTimer = Timer(Motion.FRAME_MS) { stepHover() }

    init {
        isEnabled = enabled
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        font = UIUtil.getLabelFont().deriveFont(Font.PLAIN, UIUtil.getLabelFont().size2D)
        addHyperlinkListener {
            if (isEnabled) {
                run()
            }
        }
        addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseEntered(event: java.awt.event.MouseEvent) {
                hoverTarget = 1f
                if (!hoverTimer.isRunning) {
                    hoverTimer.start()
                }
            }

            override fun mouseExited(event: java.awt.event.MouseEvent) {
                hoverTarget = 0f
                if (!hoverTimer.isRunning) {
                    hoverTimer.start()
                }
            }
        })
    }

    override fun getPreferredSize(): Dimension {
        if (tone == PillTone.SEGMENT_FIRST || tone == PillTone.SEGMENT_LAST) {
            val side = JBUI.scale(28)
            return Dimension(side, side)
        }
        val base = super.getPreferredSize()
        return Dimension(base.width + JBUI.scale(16), maxOf(base.height + JBUI.scale(8), JBUI.scale(28)))
    }

    override fun removeNotify() {
        hoverTimer.stop()
        super.removeNotify()
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val y = JBUI.scale(2)
            val pillHeight = (height - JBUI.scale(4)).coerceAtLeast(1)
            val arc = pillHeight
            val fill = when (tone) {
                PillTone.PRIMARY -> Motion.mix(ReviewColors.acceptFill, ReviewColors.acceptFillHover, hover)
                PillTone.NEUTRAL -> Motion.mix(ReviewColors.rejectFill, ReviewColors.rejectFillHover, hover)
                PillTone.SEGMENT_FIRST, PillTone.SEGMENT_LAST -> Motion.mix(ReviewColors.segmentFill, ReviewColors.segmentFillHover, hover)
            }
            canvas.color = fill
            when (tone) {
                PillTone.SEGMENT_FIRST -> canvas.fillRoundRect(0, y, width + arc, pillHeight, arc, arc)
                PillTone.SEGMENT_LAST -> canvas.fillRoundRect(-arc, y, width + arc, pillHeight, arc, arc)
                else -> canvas.fillRoundRect(0, y, width - 1, pillHeight, arc, arc)
            }
            canvas.color = ReviewColors.pillBorder
            when (tone) {
                PillTone.SEGMENT_FIRST -> {
                    canvas.drawRoundRect(0, y, width + arc, pillHeight - 1, arc, arc)
                    canvas.drawLine(width - 1, y + JBUI.scale(4), width - 1, y + pillHeight - JBUI.scale(4))
                }
                PillTone.SEGMENT_LAST -> canvas.drawRoundRect(-arc, y, width + arc - 1, pillHeight - 1, arc, arc)
                else -> canvas.drawRoundRect(0, y, width - 2, pillHeight - 1, arc, arc)
            }
            canvas.font = font
            canvas.color = when (tone) {
                PillTone.PRIMARY -> ReviewColors.acceptText
                PillTone.NEUTRAL -> Motion.mix(ReviewColors.rejectText, ReviewColors.rejectTextHover, hover)
                PillTone.SEGMENT_FIRST, PillTone.SEGMENT_LAST -> ReviewColors.ghostText
            }
            if (tone == PillTone.SEGMENT_FIRST || tone == PillTone.SEGMENT_LAST) {
                paintChevron(canvas, y, pillHeight, tone == PillTone.SEGMENT_FIRST)
            } else {
                val metrics = canvas.fontMetrics
                val label = text.orEmpty()
                val textX = (width - metrics.stringWidth(label)) / 2
                val textY = y + (pillHeight - metrics.height) / 2 + metrics.ascent
                canvas.drawString(label, textX, textY)
            }
        } finally {
            canvas.dispose()
        }
    }

    private fun paintChevron(canvas: Graphics2D, y: Int, pillHeight: Int, pointsLeft: Boolean) {
        val midY = y + pillHeight / 2
        val midX = width / 2
        val reach = JBUI.scale(4)
        val rise = JBUI.scale(4)
        val weight = maxOf(1.25f, JBUI.scale(1).toFloat())
        canvas.stroke = java.awt.BasicStroke(weight, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND)
        if (pointsLeft) {
            canvas.drawLine(midX + reach / 2, midY - rise, midX - reach / 2, midY)
            canvas.drawLine(midX - reach / 2, midY, midX + reach / 2, midY + rise)
        } else {
            canvas.drawLine(midX - reach / 2, midY - rise, midX + reach / 2, midY)
            canvas.drawLine(midX + reach / 2, midY, midX - reach / 2, midY + rise)
        }
    }

    private fun stepHover() {
        hover = Motion.mix(hover, hoverTarget, 0.45f)
        if (kotlin.math.abs(hover - hoverTarget) < 0.02f) {
            hover = hoverTarget
            hoverTimer.stop()
        }
        repaint()
    }
}
