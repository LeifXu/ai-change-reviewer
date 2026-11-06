package dev.local.aichangereviewer.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.VisibleAreaEvent
import com.intellij.openapi.editor.event.VisibleAreaListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.HyperlinkLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.local.aichangereviewer.actions.ReviewActionIds
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ReviewSessionService
import java.awt.AlphaComposite
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JLayeredPane
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Builds the floating review capsule.
 *
 * [com.intellij.openapi.editor.toolbar.floating.FloatingToolbarProvider] is
 * `@ApiStatus.Experimental` and the platform paints its own action bar, so it
 * cannot carry this capsule (progress text, radius 12, hairline, shadow).
 * The capsule sits on the editor's public [JLayeredPane]. That pane's layout
 * parks unknown children in the top corner and would shrink the scrollbar by
 * their preferred height, so the host reports a zero preferred size. The editor
 * then stretches the host only when it carries [HunkClusterHost.markFullEditorLayer].
 * The capsule is placed at the bottom center. It does not take an editor-notification row.
 */
object ReviewEditorBannerProvider {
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
        return ReviewFloatingToolbar(project, file.path, progress, unsaved, change.hunks.isNotEmpty())
    }
}

/**
 * Keeps one capsule over each editor that has pending hunks, and removes it
 * with the editor. Listeners are registered on [parent] so project close
 * drops them.
 */
internal object ReviewToolbarHost {
    private val KEY = com.intellij.openapi.util.Key.create<InstalledToolbar>("ai.change.reviewer.toolbar")

    fun sync(project: Project, editor: Editor, parent: Disposable) {
        if (editor.isDisposed || project.isDisposed) {
            return
        }
        val path = editor.virtualFile?.path
            ?: FileDocumentManager.getInstance().getFile(editor.document)?.path
        val service = project.service<ReviewSessionService>()
        val installed = editor.getUserData(KEY)
        if (path == null) {
            installed?.let { detach(editor, it) }
            return
        }
        val show = service.state == CaptureState.CAPTURING &&
            service.changes.any { it.path == path && it.hunks.isNotEmpty() }
        if (!show) {
            installed?.let { conceal(editor, it) }
            return
        }
        if (installed != null) {
            installed.concealing = false
            installed.bar.cancelConceal()
        }
        val bar = installed?.bar ?: install(project, editor, path, parent)
        bar.refresh(project, editor, path)
    }

    fun hide(editor: Editor) {
        editor.getUserData(KEY)?.let { detach(editor, it) }
    }

    fun refreshOpen(project: Project) {
        if (project.isDisposed) {
            return
        }
        for (editor in com.intellij.openapi.editor.EditorFactory.getInstance().editorList) {
            if (editor.project == project) {
                editor.getUserData(KEY)?.bar?.refreshFromCaret(project, editor)
            }
        }
    }

    private fun install(project: Project, editor: Editor, path: String, parent: Disposable): ReviewFloatingToolbar {
        val bar = ReviewFloatingToolbar(project, path, "0/0", unsaved = false, enabled = true)
        val overlay = ReviewToolbarOverlay(editor, bar)
        val installed = InstalledToolbar(bar, overlay)
        editor.putUserData(KEY, installed)
        reserveTail(editor, installed)
        val typing = object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                bar.noteTyping()
            }
        }
        editor.document.addDocumentListener(typing, parent)
        installed.typing = typing
        val anchor = editor.component
        val mover = object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) = overlay.relayout()
            override fun componentMoved(event: ComponentEvent) = overlay.relayout()
        }
        val hierarchy = HierarchyListener { event ->
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) {
                attachLayer(editor, overlay, bar)
                overlay.relayout()
            }
        }
        val visible = VisibleAreaListener { _: VisibleAreaEvent -> overlay.relayout() }
        val caret = object : CaretListener {
            override fun caretPositionChanged(event: CaretEvent) {
                bar.refreshFromCaret(project, editor)
                overlay.relayout()
            }
        }
        anchor.addComponentListener(mover)
        anchor.addHierarchyListener(hierarchy)
        editor.scrollingModel.addVisibleAreaListener(visible)
        editor.caretModel.addCaretListener(caret)
        installed.mover = mover
        installed.hierarchy = hierarchy
        installed.visible = visible
        installed.caret = caret
        Disposer.register(parent) { detach(editor, installed) }
        attachLayer(editor, overlay, bar)
        overlay.relayout()
        return bar
    }

    private fun attachLayer(editor: Editor, overlay: ReviewToolbarOverlay, bar: ReviewFloatingToolbar) {
        if (overlay.parent != null || editor.isDisposed) {
            return
        }
        val layered = editorLayer(editor.component) ?: return
        // Without this marker, EditorImpl.doLayout collapses the host to its
        // 0×0 preferred size. pin() then restores the full bounds, which
        // invalidates the pane and doLayout runs again. The capsule flickers.
        HunkClusterHost.markFullEditorLayer(overlay)
        // add(Component, Int) is an index, not a layer. Set the layer first.
        layered.setLayer(overlay, JLayeredPane.PALETTE_LAYER)
        layered.add(overlay)
        bar.reveal()
    }

    /**
     * The editor component is a panel whose layered pane is a child, not an
     * ancestor. Search children first so the capsule is parented to that pane.
     */
    private fun editorLayer(component: java.awt.Component): JLayeredPane? {
        if (component is JLayeredPane) {
            return component
        }
        val pending = ArrayDeque<java.awt.Component>()
        pending.add(component)
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (current is JLayeredPane) {
                return current
            }
            if (current is java.awt.Container) {
                for (child in current.components) {
                    pending.add(child)
                }
            }
        }
        return SwingUtilities.getAncestorOfClass(JLayeredPane::class.java, component) as? JLayeredPane
    }

    private fun detach(editor: Editor, installed: InstalledToolbar) {
        if (editor.getUserData(KEY) !== installed) {
            return
        }
        editor.putUserData(KEY, null)
        if (!editor.isDisposed) {
            installed.typing?.let { editor.document.removeDocumentListener(it) }
            releaseTail(editor, installed)
        }
        val anchor = if (editor.isDisposed) null else editor.component
        installed.mover?.let { anchor?.removeComponentListener(it) }
        installed.hierarchy?.let { anchor?.removeHierarchyListener(it) }
        if (!editor.isDisposed) {
            installed.visible?.let { editor.scrollingModel.removeVisibleAreaListener(it) }
            installed.caret?.let { editor.caretModel.removeCaretListener(it) }
        }
        installed.bar.stopMotion()
        val parent = installed.overlay.parent
        parent?.remove(installed.overlay)
        parent?.repaint()
    }

    private class InstalledToolbar(
        val bar: ReviewFloatingToolbar,
        val overlay: ReviewToolbarOverlay,
    ) {
        var mover: ComponentAdapter? = null
        var hierarchy: HierarchyListener? = null
        var visible: VisibleAreaListener? = null
        var caret: CaretListener? = null
        var typing: DocumentListener? = null
        var extraLines: Int? = null
        var concealing: Boolean = false
    }

    private fun conceal(editor: Editor, installed: InstalledToolbar) {
        if (installed.concealing) {
            return
        }
        installed.concealing = true
        installed.bar.conceal {
            if (editor.getUserData(KEY) === installed) {
                detach(editor, installed)
            }
        }
    }

    /**
     * Leaves a few blank lines under the last row so the capsule can sit in
     * that margin instead of covering the last visible line of code.
     */
    private fun reserveTail(editor: Editor, installed: InstalledToolbar) {
        if (installed.extraLines != null || editor.isDisposed) {
            return
        }
        val settings = editor.settings
        installed.extraLines = settings.additionalLinesCount
        val need = 3
        if (settings.additionalLinesCount < need) {
            settings.additionalLinesCount = need
        }
    }

    private fun releaseTail(editor: Editor, installed: InstalledToolbar) {
        val previous = installed.extraLines ?: return
        installed.extraLines = null
        if (!editor.isDisposed) {
            editor.settings.additionalLinesCount = previous
        }
    }
}

/**
 * Transparent host over one editor.
 *
 * Preferred size stays empty so the editor layered pane does not shorten the
 * scrollbar. After that pane lays this host out, [pin] covers the editor and
 * puts the capsule on the bottom center. Hits land only on the capsule.
 */
internal class ReviewToolbarOverlay(
    private val editor: Editor,
    private val bar: ReviewFloatingToolbar,
) : JComponent() {
    private var pinning = false

    init {
        isOpaque = false
        layout = null
        isFocusable = false
        add(bar)
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) = pin()
            override fun componentMoved(event: ComponentEvent) = pin()
        })
    }

    override fun getPreferredSize(): Dimension = Dimension(0, 0)

    override fun getMinimumSize(): Dimension = Dimension(0, 0)

    fun relayout() {
        pin()
    }

    override fun doLayout() {
        placeBar()
    }

    private fun pin() {
        if (pinning || editor.isDisposed || !isDisplayable) {
            return
        }
        val host = parent ?: return
        pinning = true
        try {
            if (x != 0 || y != 0 || width != host.width || height != host.height) {
                setBounds(0, 0, host.width, host.height)
            }
            placeBar()
        } finally {
            pinning = false
        }
    }

    private fun placeBar() {
        if (width <= 0 || height <= 0) {
            return
        }
        val size = bar.preferredSize
        val margin = JBUI.scale(ReviewTheme.SPACE_LG)
        val nextX = ((width - size.width) / 2).coerceAtLeast(0)
        val nextY = (height - size.height - margin).coerceAtLeast(0)
        if (bar.x == nextX && bar.y == nextY && bar.width == size.width && bar.height == size.height) {
            return
        }
        bar.setBounds(nextX, nextY, size.width, size.height)
    }

    override fun contains(x: Int, y: Int): Boolean = bar.acceptsHits() && bar.bounds.contains(x, y)
}

/**
 * Bottom-center capsule: chevrons, "2 of 5", primary Accept file, quiet Reject file.
 */
internal class ReviewFloatingToolbar(
    private val project: Project,
    private var path: String,
    progress: String,
    unsaved: Boolean,
    enabled: Boolean,
) : JPanel(FlowLayout(FlowLayout.CENTER, JBUI.scale(ReviewTheme.SPACE_SM), 0)) {
    private val progressLabel = JLabel()
    private val previous = PillLink("↑", PillTone.SEGMENT_FIRST, true) { ReviewOperations.previous(project) }
    private val next = PillLink("↓", PillTone.SEGMENT_LAST, true) { ReviewOperations.next(project) }
    private val accept = PillLink("Accept file", PillTone.PRIMARY, enabled) { ReviewOperations.acceptFile(project, path) }
    private val reject = PillLink("Reject file", PillTone.NEUTRAL, enabled) { ReviewOperations.rejectFile(project, path) }
    private var shown = 1f
    private var shownTarget = 1f
    private var quietUntil = 0L
    private var onHidden: (() -> Unit)? = null
    private val timer = Timer(Motion.FRAME_MS) { stepReveal() }

    init {
        isOpaque = false
        isFocusable = false
        border = JBUI.Borders.empty(ReviewTheme.SPACE_SM, ReviewTheme.SPACE_MD)
        progressLabel.name = ReviewEditorBannerProvider.PROGRESS_NAME
        progressLabel.font = ReviewTheme.semibold()
        progressLabel.foreground = ReviewColors.captionText
        previous.toolTipText = shortcutTip("Previous change", ReviewActionIds.PREVIOUS_CHANGE)
        next.toolTipText = shortcutTip("Next change", ReviewActionIds.NEXT_CHANGE)
        accept.toolTipText = shortcutTip("Accept file", ReviewActionIds.ACCEPT_FILE)
        reject.toolTipText = shortcutTip("Reject file", ReviewActionIds.REJECT_FILE)
        add(previous)
        add(next)
        add(progressLabel)
        add(accept)
        add(reject)
        apply(progress, unsaved, enabled)
        for (child in components) {
            (child as? JComponent)?.isFocusable = false
        }
    }

    fun refresh(project: Project, editor: Editor, filePath: String) {
        path = filePath
        val offset = editor.caretModel.offset
        val progress = ReviewNavigator.progressLabel(project, filePath, offset)
        val unsaved = FileDocumentManager.getInstance().isDocumentUnsaved(editor.document)
        val pending = project.service<ReviewSessionService>().changes
            .any { it.path == filePath && it.hunks.isNotEmpty() }
        apply(progress, unsaved, pending)
        revalidate()
    }

    fun refreshFromCaret(project: Project, editor: Editor) {
        val filePath = editor.virtualFile?.path ?: path
        refresh(project, editor, filePath)
    }

    fun acceptsHits(): Boolean = shown > 0.08f

    fun reveal() {
        onHidden = null
        if (!MotionGate.active(project)) {
            shown = 1f
            shownTarget = 1f
            return
        }
        shown = 0f
        shownTarget = 1f
        if (!timer.isRunning) {
            timer.start()
        }
        repaint()
    }

    fun cancelConceal() {
        if (onHidden == null) {
            return
        }
        onHidden = null
        shownTarget = 1f
        if (MotionGate.active(project) && !timer.isRunning) {
            timer.start()
        }
    }

    /** Fades the capsule away, then runs [done]. Tests take the instant path. */
    fun conceal(done: () -> Unit) {
        if (!MotionGate.active(project)) {
            shown = 0f
            shownTarget = 0f
            done()
            return
        }
        onHidden = done
        shownTarget = 0f
        if (!timer.isRunning) {
            timer.start()
        }
    }

    fun noteTyping() {
        if (!MotionGate.active(project)) {
            return
        }
        quietUntil = System.currentTimeMillis() + TYPING_QUIET_MS
        if (!timer.isRunning) {
            timer.start()
        }
    }

    fun stopMotion() {
        timer.stop()
    }

    override fun getPreferredSize(): Dimension {
        val base = super.getPreferredSize()
        return Dimension(base.width.coerceAtLeast(JBUI.scale(280)), base.height.coerceAtLeast(JBUI.scale(40)))
    }

    override fun paint(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            val amount = shown.coerceIn(0f, 1f)
            val slide = ((1f - Motion.easeOutCubic(amount)) * JBUI.scale(ReviewTheme.ENTER_SLIDE_PX)).toInt()
            canvas.translate(0, slide)
            if (amount < 0.999f) {
                canvas.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, amount)
            }
            super.paint(canvas)
        } finally {
            canvas.dispose()
        }
    }

    override fun paintComponent(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val arc = JBUI.scale(ReviewTheme.RADIUS_LG)
            val shadow = JBUI.scale(ReviewTheme.SPACE_XS)
            canvas.color = Motion.withAlpha(UIUtil.getPanelBackground().darker(), 0.10f)
            canvas.fillRoundRect(shadow, shadow + 2, width - shadow, height - shadow - 1, arc, arc)
            canvas.color = Motion.withAlpha(UIUtil.getPanelBackground(), ReviewTheme.SURFACE_ALPHA)
            canvas.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
            canvas.color = ReviewColors.barBorder
            canvas.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
        } finally {
            canvas.dispose()
        }
    }

    private fun apply(progress: String, unsaved: Boolean, enabled: Boolean) {
        progressLabel.text = caption(progress)
        progressLabel.foreground = ReviewColors.captionText
        val accessible = accessibleCaption(progress, unsaved)
        progressLabel.accessibleContext.accessibleName = accessible
        progressLabel.toolTipText = if (unsaved) "Not saved" else null
        accept.isEnabled = enabled
        reject.isEnabled = enabled
    }

    private fun stepReveal() {
        val typing = System.currentTimeMillis() < quietUntil
        val target = if (typing) 0f else shownTarget
        shown = Motion.mix(shown, target, 0.35f)
        if (kotlin.math.abs(shown - target) < 0.02f) {
            shown = target
        }
        if (!typing && onHidden != null && shown <= 0.02f) {
            timer.stop()
            val done = onHidden
            onHidden = null
            done?.invoke()
            return
        }
        val settling = typing || onHidden != null || kotlin.math.abs(shown - shownTarget) > 0.02f
        if (!settling) {
            timer.stop()
        }
        repaint()
    }

    companion object {
        fun caption(progress: String): String {
            val match = Regex("""(\d+)\s*/\s*(\d+)""").find(progress)
            if (match != null) {
                return "${match.groupValues[1]} of ${match.groupValues[2]}"
            }
            return progress
        }

        fun accessibleCaption(progress: String, unsaved: Boolean): String {
            val shown = caption(progress)
            return if (unsaved) "$shown, not saved" else shown
        }

        private fun shortcutTip(label: String, actionId: String): String {
            val shortcut = KeymapUtil.getFirstKeyboardShortcutText(actionId)
            return if (shortcut.isBlank()) label else "$label ($shortcut)"
        }

        private const val TYPING_QUIET_MS: Long = 800
    }
}

internal enum class PillTone {
    PRIMARY,
    NEUTRAL,
    SEGMENT_FIRST,
    SEGMENT_LAST,
}

/**
 * Compact link painted as a capsule. [HyperlinkLabel.doClick] stays the test hook.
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
        isFocusable = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        font = if (tone == PillTone.PRIMARY) ReviewTheme.semibold() else ReviewTheme.regular()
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
        val pad = if (tone == PillTone.SEGMENT_FIRST || tone == PillTone.SEGMENT_LAST) {
            JBUI.scale(28)
        } else {
            base.width + JBUI.scale(ReviewTheme.SPACE_LG)
        }
        return Dimension(pad.coerceAtLeast(JBUI.scale(28)), JBUI.scale(26))
    }

    override fun paint(graphics: Graphics) {
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val arc = JBUI.scale(ReviewTheme.RADIUS_SM)
            val fill = when (tone) {
                PillTone.PRIMARY -> Motion.mix(ReviewColors.acceptFill, ReviewColors.acceptFillHover, hover)
                PillTone.NEUTRAL -> Motion.mix(ReviewColors.rejectFill, ReviewColors.rejectFillHover, hover)
                else -> Motion.mix(ReviewColors.segmentFill, ReviewColors.segmentFillHover, hover)
            }
            canvas.color = fill
            canvas.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
            if (tone == PillTone.PRIMARY || hover > 0.05f) {
                canvas.color = ReviewColors.pillBorder
                canvas.drawRoundRect(0, 0, width - 2, height - 2, arc, arc)
            }
            canvas.font = font
            canvas.color = when (tone) {
                PillTone.PRIMARY -> ReviewColors.acceptText
                else -> ReviewColors.captionText
            }
            val label = text.orEmpty()
            val metrics = canvas.fontMetrics
            val textX = (width - metrics.stringWidth(label)) / 2
            val textY = (height - metrics.height) / 2 + metrics.ascent
            canvas.drawString(label, textX, textY)
        } finally {
            canvas.dispose()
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

    override fun removeNotify() {
        hoverTimer.stop()
        super.removeNotify()
    }
}
