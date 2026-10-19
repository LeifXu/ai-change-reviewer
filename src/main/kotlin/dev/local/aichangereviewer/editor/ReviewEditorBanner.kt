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
        myTextLabel.name = ReviewEditorBannerProvider.PROGRESS_NAME
        myLinksPanel.add(PillLink("Accept file", PillTone.PRIMARY, filePending) {
            ReviewOperations.acceptFile(project, path)
        })
        myLinksPanel.add(PillLink("Reject file", PillTone.NEUTRAL, filePending) {
            ReviewOperations.rejectFile(project, path)
        })
        val navigation = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0))
        navigation.isOpaque = false
        navigation.add(PillLink("Previous", PillTone.SEGMENT_FIRST, true) { ReviewOperations.previous(project) })
        navigation.add(PillLink("Next", PillTone.SEGMENT_LAST, true) { ReviewOperations.next(project) })
        myLinksPanel.add(navigation)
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
            val trackY = height - JBUI.scale(7)
            val trackX = JBUI.scale(16)
            val trackWidth = (width - trackX * 2).coerceAtLeast(1)
            val trackHeight = JBUI.scale(3)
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
            val x = (myTextLabel.x - diameter - JBUI.scale(4)).coerceAtLeast(JBUI.scale(8))
            val y = myTextLabel.y + (myTextLabel.height - diameter) / 2
            canvas.color = ReviewColors.unsavedDot
            canvas.fillOval(x, y, diameter, diameter)
        } finally {
            canvas.dispose()
        }
    }

    private fun applyChrome() {
        isOpaque = false
        border = JBUI.Borders.empty(10, 18, 14, 16)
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
        fun caption(progress: String, unsaved: Boolean): String {
            val shown = "Review $progress"
            return if (unsaved) "$shown · not saved" else shown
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
        font = UIUtil.getLabelFont()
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
        val base = super.getPreferredSize()
        val extra = if (tone == PillTone.SEGMENT_FIRST || tone == PillTone.SEGMENT_LAST) JBUI.scale(12) else JBUI.scale(18)
        return Dimension(base.width + extra, maxOf(base.height + JBUI.scale(6), JBUI.scale(26)))
    }

    override fun removeNotify() {
        hoverTimer.stop()
        super.removeNotify()
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = height
            val fill = when (tone) {
                PillTone.PRIMARY -> Motion.mix(ReviewColors.acceptFill, ReviewColors.acceptFillHover, hover)
                PillTone.NEUTRAL -> Motion.mix(ReviewColors.rejectFill, ReviewColors.rejectFillHover, hover)
                PillTone.SEGMENT_FIRST, PillTone.SEGMENT_LAST -> Motion.mix(ReviewColors.ghostFill, ReviewColors.ghostFillHover, hover)
            }
            canvas.color = fill
            canvas.fillRoundRect(0, JBUI.scale(2), width - 1, height - JBUI.scale(4), arc, arc)
            canvas.color = ReviewColors.pillBorder
            canvas.drawRoundRect(0, JBUI.scale(2), width - 2, height - JBUI.scale(5), arc, arc)
        } finally {
            canvas.dispose()
        }
        foreground = when (tone) {
            PillTone.PRIMARY -> ReviewColors.acceptText
            PillTone.NEUTRAL -> Motion.mix(ReviewColors.rejectText, ReviewColors.rejectTextHover, hover)
            PillTone.SEGMENT_FIRST, PillTone.SEGMENT_LAST -> ReviewColors.ghostText
        }
        super.paintComponent(graphics)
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
