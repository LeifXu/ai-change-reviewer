package dev.local.aichangereviewer.toolwindow

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.local.aichangereviewer.actions.ReviewActionIds
import dev.local.aichangereviewer.editor.EditorReviewHost
import dev.local.aichangereviewer.editor.Motion
import dev.local.aichangereviewer.editor.MotionGate
import dev.local.aichangereviewer.editor.ReviewColors
import dev.local.aichangereviewer.external.AgentTurnLog
import dev.local.aichangereviewer.editor.ReviewDiff
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.CaptureStateListener
import dev.local.aichangereviewer.session.FileChange
import dev.local.aichangereviewer.session.HunkKind
import dev.local.aichangereviewer.session.ReviewHunk
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.session.SessionFiles
import dev.local.aichangereviewer.session.SessionListener
import dev.local.aichangereviewer.session.SessionSnapshot
import dev.local.aichangereviewer.session.label
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.GridLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.ListSelectionModel
import javax.swing.Timer

/**
 * Native tool-window body: capture state, changed files, and the hunks of the selected file.
 *
 * Accept and reject run on the session model. Opening a hunk uses [OpenFileDescriptor].
 * Editor markers live in [EditorReviewHost]. The action buttons are two fixed rows at the
 * bottom of this panel. A wrapping row used to paint over the IDE status bar when the
 * tool window was narrow.
 */
class ReviewToolWindowPanel(private val project: Project) : JBPanel<ReviewToolWindowPanel>(BorderLayout()), Disposable {

    private val projectNameLabel = JBLabel()
    private val captureStateLabel = JBLabel()
    private val sessionLabel = JBLabel()
    private val changeCountLabel = JBLabel()
    private val progressLabel = JBLabel()
    private val turnsLabel = JBLabel()
    private val captureDot = CaptureDot()
    private val progressBar = ThinProgress()
    private var barValue = 0
    private var barTarget = 0
    private val chromeTimer = Timer(Motion.FRAME_MS) { onChromeTick() }
    private val listModel = DefaultListModel<String>()
    private val changeList = JBList(listModel)
    private val hunkModel = DefaultListModel<String>()
    private val hunkList = JBList(hunkModel)
    private val hunkIds = ArrayList<String>()
    private val acceptButton = JButton("Accept")
    private val rejectButton = JButton("Reject")
    private val acceptFileButton = JButton("Accept all")
    private val rejectFileButton = JButton("Reject all")
    private val acceptSessionButton = JButton("Accept session")
    private val rejectSessionButton = JButton("Reject session")
    private val openButton = JButton("Open")
    private val diffButton = JButton("Show diff")
    private val reviewActionPanel = JBPanel<JBPanel<*>>(
        GridLayout(2, 4, JBUI.scale(4), JBUI.scale(4)),
    )
    private var snapshot = emptySnapshot()
    private var selectedPath: String? = null
    private var selectedHunkId: String? = null
    private var rendering = false
    private var disposed = false

    internal val projectNameText: String
        get() = projectNameLabel.text

    internal val captureStateText: String
        get() = captureStateLabel.text

    internal val sessionText: String
        get() = sessionLabel.text

    internal val changeCountText: String
        get() = changeCountLabel.text

    internal val progressText: String
        get() = progressLabel.text

    internal val turnsText: String
        get() = turnsLabel.text

    internal val changeRows: List<String>
        get() = List(listModel.size()) { index -> listModel.getElementAt(index) }

    internal val hunkRows: List<String>
        get() = List(hunkModel.size()) { index -> hunkModel.getElementAt(index) }

    internal val reviewActions: JComponent
        get() = reviewActionPanel

    init {
        border = JBUI.Borders.empty(8, 10, 8, 10)
        preferredSize = JBUI.size(520, 480)

        changeList.visibleRowCount = 6
        changeList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        changeList.cellRenderer = FileChangeRenderer()
        changeList.fixedCellHeight = JBUI.scale(36)
        hunkList.emptyText.text = "No hunks in this file"
        hunkList.visibleRowCount = 8
        hunkList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        hunkList.cellRenderer = HunkRenderer()
        hunkList.fixedCellHeight = JBUI.scale(32)
        chromeTimer.isRepeats = true
        styleButtons()

        val statusRow = JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
            isOpaque = false
            add(captureDot)
            add(captureStateLabel)
        }
        val metrics = JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, JBUI.scale(12), 0)).apply {
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
            add(changeCountLabel)
            add(progressLabel)
        }
        val details = JBPanel<JBPanel<*>>().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            alignmentX = LEFT_ALIGNMENT
            isOpaque = false
            add(sectionLabel("Session"))
            add(statusRow)
            add(projectNameLabel)
            add(sessionLabel)
            add(Box.createVerticalStrut(JBUI.scale(6)))
            add(sectionLabel("Progress"))
            add(metrics)
            add(Box.createVerticalStrut(JBUI.scale(4)))
            add(progressBar)
            add(Box.createVerticalStrut(JBUI.scale(4)))
            add(turnsLabel)
        }
        listOf(projectNameLabel, sessionLabel, changeCountLabel, progressLabel, turnsLabel).forEach {
            it.alignmentX = LEFT_ALIGNMENT
        }
        sessionLabel.foreground = ReviewColors.mutedText
        projectNameLabel.foreground = ReviewColors.mutedText
        turnsLabel.foreground = ReviewColors.mutedText
        reviewActionPanel.add(acceptButton)
        reviewActionPanel.add(rejectButton)
        reviewActionPanel.add(acceptFileButton)
        reviewActionPanel.add(rejectFileButton)
        reviewActionPanel.add(acceptSessionButton)
        reviewActionPanel.add(rejectSessionButton)
        reviewActionPanel.add(openButton)
        reviewActionPanel.add(diffButton)
        val body = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            add(details, BorderLayout.NORTH)
            add(JBScrollPane(changeList), BorderLayout.CENTER)
            add(JBScrollPane(hunkList), BorderLayout.SOUTH)
        }
        add(createToolbar(), BorderLayout.NORTH)
        add(body, BorderLayout.CENTER)
        add(reviewActionPanel, BorderLayout.SOUTH)
        project.service<EditorReviewHost>()

        changeList.addListSelectionListener { event ->
            if (rendering || event.valueIsAdjusting) {
                return@addListSelectionListener
            }
            val index = changeList.selectedIndex
            selectedPath = snapshot.changes.getOrNull(index)?.path
            selectedHunkId = null
            renderHunks()
        }
        hunkList.addListSelectionListener { event ->
            if (rendering || event.valueIsAdjusting) {
                return@addListSelectionListener
            }
            val index = hunkList.selectedIndex
            selectedHunkId = hunkIds.getOrNull(index)
            updateButtons()
        }
        acceptButton.addActionListener { selectedHunk { path, id -> service().acceptHunk(path, id) } }
        rejectButton.addActionListener { selectedHunk { path, id -> service().rejectHunk(path, id) } }
        acceptFileButton.addActionListener { selectedFile { path -> service().acceptFile(path) } }
        rejectFileButton.addActionListener { selectedFile { path -> service().rejectFile(path) } }
        acceptSessionButton.addActionListener { service().acceptSession() }
        rejectSessionButton.addActionListener { service().rejectSession() }
        openButton.addActionListener { openSelectedHunk() }
        diffButton.addActionListener { showSelectedDiff() }
        changeList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (event.clickCount != 2 || event.button != MouseEvent.BUTTON1) {
                    return
                }
                val index = changeList.locationToIndex(event.point)
                if (index >= 0) {
                    openListedChange(index)
                }
            }
        })

        val bus = project.messageBus.connect(this)
        bus.subscribe(
            ReviewSessionService.TOPIC,
            CaptureStateListener { renderLater(currentSnapshot()) },
        )
        bus.subscribe(
            ReviewSessionService.SESSION_TOPIC,
            SessionListener { next -> renderLater(next) },
        )
        render(currentSnapshot())
    }

    override fun dispose() {
        disposed = true
        chromeTimer.stop()
        log.debug("Disposed AI Change Reviewer tool window for '${project.name}'")
    }

    private fun createToolbar(): java.awt.Component {
        val group = ActionManager.getInstance().getAction(ReviewActionIds.TOOLBAR) as ActionGroup
        val toolbar = ActionManager.getInstance().createActionToolbar(
            ReviewActionIds.TOOLBAR_PLACE,
            group,
            true,
        )
        toolbar.targetComponent = this
        return toolbar.component
    }

    private fun service(): ReviewSessionService = project.service()

    private fun currentSnapshot(): SessionSnapshot = service().snapshot()

    private fun selectedHunk(action: (String, String) -> Unit) {
        val path = selectedPath ?: return
        val hunkId = selectedHunkId ?: return
        action(path, hunkId)
    }

    private fun selectedFile(action: (String) -> Unit) {
        val path = selectedPath ?: return
        action(path)
    }

    private fun openSelectedHunk() {
        val change = selectedChange() ?: return
        val hunk = selectedHunk() ?: return
        val file = SessionFiles.find(change.path) ?: return
        val line = when (hunk.kind) {
            HunkKind.DELETED -> hunk.startLine1
            else -> hunk.startLine2
        }
        OpenFileDescriptor(project, file, line.coerceAtLeast(0), 0).navigate(true)
    }

    private fun showSelectedDiff() {
        val change = selectedChange() ?: return
        ReviewDiff.show(project, change)
    }

    internal fun openListedChange(index: Int) {
        val change = snapshot.changes.getOrNull(index) ?: return
        val hunk = change.hunks.minWithOrNull(
            compareBy<ReviewHunk>({ it.startOffset2 }, { it.startOffset1 }, { it.id }),
        ) ?: return
        val file = SessionFiles.find(change.path) ?: return
        OpenFileDescriptor(project, file, hunk.startLine2.coerceAtLeast(0), 0).navigate(true)
    }

    private fun selectedChange(): FileChange? {
        val path = selectedPath ?: return null
        return snapshot.changes.firstOrNull { it.path == path }
    }

    private fun selectedHunk(): ReviewHunk? {
        val hunkId = selectedHunkId ?: return null
        return selectedChange()?.hunks?.firstOrNull { it.id == hunkId }
    }

    private fun renderLater(snapshot: SessionSnapshot) {
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) {
            render(snapshot)
        } else {
            application.invokeLater {
                if (!disposed && !project.isDisposed) {
                    render(snapshot)
                }
            }
        }
    }

    private fun render(snapshot: SessionSnapshot) {
        this.snapshot = snapshot
        rendering = true
        try {
            projectNameLabel.text = "Project: ${project.name}"
            captureStateLabel.text = snapshot.state.label()
            sessionLabel.text = "Session: ${snapshot.sessionId ?: "(none)"}"
            changeCountLabel.text = "Changes: ${snapshot.changes.size}"
            progressLabel.text = snapshot.progress.label()
            turnsLabel.text = turnsLine(snapshot.sessionId)
            captureDot.active = snapshot.state == CaptureState.CAPTURING
            val fraction = if (snapshot.progress.total == 0) {
                0f
            } else {
                snapshot.progress.reviewed.toFloat() / snapshot.progress.total.toFloat()
            }
            barTarget = (fraction.coerceIn(0f, 1f) * 1000f).toInt()
            if (!MotionGate.active(project)) {
                barValue = barTarget
                progressBar.fraction = barValue / 1000f
                progressBar.repaint()
                captureDot.phase = 1f
                chromeTimer.stop()
            } else {
                kickChrome()
            }
            renderEmpty(snapshot.state, snapshot.changes.isEmpty())
            listModel.clear()
            for (change in snapshot.changes) {
                listModel.addElement(fileRow(change))
            }
            val index = snapshot.changes.indexOfFirst { it.path == selectedPath }
            val select = when {
                index >= 0 -> index
                snapshot.changes.isNotEmpty() -> 0
                else -> -1
            }
            if (select >= 0) {
                selectedPath = snapshot.changes[select].path
                changeList.selectedIndex = select
            } else {
                selectedPath = null
                changeList.clearSelection()
            }
            renderHunks()
        } finally {
            rendering = false
        }
    }

    private fun renderHunks() {
        val change = selectedChange()
        hunkModel.clear()
        hunkIds.clear()
        if (change == null) {
            selectedHunkId = null
            updateButtons()
            return
        }
        val hunks = change.hunks.sortedWith(compareBy({ it.startOffset2 }, { it.startOffset1 }, { it.id }))
        for (hunk in hunks) {
            hunkIds.add(hunk.id)
            hunkModel.addElement("${hunk.lineLabel()}  ${hunk.kind}  ${hunk.status}  ${hunk.preview()}")
        }
        val index = hunks.indexOfFirst { it.id == selectedHunkId }
        rendering = true
        try {
            if (index >= 0) {
                hunkList.selectedIndex = index
            } else if (hunks.isNotEmpty()) {
                selectedHunkId = hunks[0].id
                hunkList.selectedIndex = 0
            } else {
                selectedHunkId = null
                hunkList.clearSelection()
            }
        } finally {
            rendering = false
        }
        updateButtons()
    }

    private fun updateButtons() {
        val change = selectedChange()
        val hasHunk = change != null && selectedHunkId != null && change.hunks.any { it.id == selectedHunkId }
        val filePending = change?.hunks?.isNotEmpty() == true
        val sessionPending = snapshot.changes.any { it.hunks.isNotEmpty() }
        acceptButton.isEnabled = hasHunk
        rejectButton.isEnabled = hasHunk
        openButton.isEnabled = hasHunk && SessionFiles.find(change.path) != null
        acceptFileButton.isEnabled = filePending
        rejectFileButton.isEnabled = filePending
        acceptSessionButton.isEnabled = sessionPending
        rejectSessionButton.isEnabled = sessionPending
        diffButton.isEnabled = change != null
    }

    private fun turnsLine(sessionId: String?): String {
        val turns = project.service<AgentTurnLog>().turns(sessionId)
        if (turns.isEmpty()) {
            return "Turns: 0"
        }
        val last = turns.last()
        val files = last.filesChanged.size
        val fileWord = if (files == 1) "file" else "files"
        return "Turns: ${turns.size}  last ${last.source} $files $fileWord"
    }

    private fun fileRow(change: FileChange): String {
        val pending = change.hunks.size
        val total = pending + change.reviewedHunks
        val hunks = if (total == 1) "1 hunk" else "$total hunks"
        return change.displayLabel(project.basePath) + "  $hunks, $pending pending"
    }

    private fun styleButtons() {
        styleButton(acceptButton, primary = true)
        styleButton(rejectButton, primary = false)
        styleButton(acceptFileButton, primary = true)
        styleButton(rejectFileButton, primary = false)
        styleButton(acceptSessionButton, primary = true)
        styleButton(rejectSessionButton, primary = false)
        styleButton(openButton, primary = false)
        styleButton(diffButton, primary = false)
    }

    private fun styleButton(button: JButton, primary: Boolean) {
        button.isFocusPainted = false
        button.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        button.putClientProperty("JButton.buttonType", if (primary) "default" else "borderless")
    }

    private fun sectionLabel(title: String): JBLabel {
        return JBLabel(title).apply {
            foreground = ReviewColors.mutedText
            font = UIUtil.getLabelFont().deriveFont(UIUtil.getLabelFont().size2D - 1f)
            border = JBUI.Borders.empty(2, 0, 2, 0)
            alignmentX = LEFT_ALIGNMENT
        }
    }

    private fun renderEmpty(state: CaptureState, noChanges: Boolean) {
        val empty = changeList.emptyText
        empty.clear()
        if (!noChanges) {
            empty.text = "No file changes"
            return
        }
        if (state == CaptureState.IDLE) {
            empty.appendLine("Nothing to review yet", SimpleTextAttributes.REGULAR_ATTRIBUTES, null)
            empty.appendLine(
                "Capture a session, then review the edits.",
                SimpleTextAttributes.GRAYED_ATTRIBUTES,
                null,
            )
            empty.appendLine("Start capture", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { _ ->
                if (!project.isDisposed) {
                    service().startCapture()
                }
            }
        } else {
            empty.appendLine("No changes yet", SimpleTextAttributes.REGULAR_ATTRIBUTES, null)
            empty.appendLine(
                "Edits show up here while capture is running.",
                SimpleTextAttributes.GRAYED_ATTRIBUTES,
                null,
            )
        }
    }

    private fun kickChrome() {
        if (!chromeTimer.isRunning) {
            chromeTimer.start()
        }
    }

    private fun onChromeTick() {
        if (disposed || project.isDisposed) {
            chromeTimer.stop()
            return
        }
        val delta = barTarget - barValue
        if (delta != 0) {
            val step = maxOf(8, kotlin.math.abs(delta) / 6)
            barValue = if (kotlin.math.abs(delta) <= step) barTarget else barValue + step * delta.sign()
            progressBar.fraction = barValue / 1000f
            progressBar.repaint()
        }
        val pulsing = snapshot.state == CaptureState.CAPTURING && MotionGate.active(project)
        if (pulsing) {
            captureDot.phase = CaptureDot.pulse(System.currentTimeMillis())
            captureDot.repaint()
        }
        if (delta == 0 && !pulsing) {
            chromeTimer.stop()
        }
    }

    private fun Int.sign(): Int = when {
        this > 0 -> 1
        this < 0 -> -1
        else -> 0
    }

    private fun emptySnapshot(): SessionSnapshot {
        return project.service<ReviewSessionService>().snapshot()
    }

    companion object {
        private val log = logger<ReviewToolWindowPanel>()
    }
}
