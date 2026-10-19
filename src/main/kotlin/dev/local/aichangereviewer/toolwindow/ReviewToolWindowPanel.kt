package dev.local.aichangereviewer.toolwindow

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import dev.local.aichangereviewer.actions.ReviewActionIds
import dev.local.aichangereviewer.session.CaptureStateListener
import dev.local.aichangereviewer.session.FileChange
import dev.local.aichangereviewer.session.FileContent
import dev.local.aichangereviewer.session.HunkKind
import dev.local.aichangereviewer.session.ReviewHunk
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.session.SessionFiles
import dev.local.aichangereviewer.session.SessionListener
import dev.local.aichangereviewer.session.SessionSnapshot
import dev.local.aichangereviewer.session.label
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.ListSelectionModel

/**
 * Native tool-window body: capture state, changed files, and the hunks of the selected file.
 *
 * Accept and reject run on the session model. Opening a hunk uses [OpenFileDescriptor].
 * The embedded editor highlighter is intentionally not part of this view.
 */
class ReviewToolWindowPanel(private val project: Project) : JBPanel<ReviewToolWindowPanel>(BorderLayout()), Disposable {

    private val projectNameLabel = JBLabel()
    private val captureStateLabel = JBLabel()
    private val sessionLabel = JBLabel()
    private val changeCountLabel = JBLabel()
    private val progressLabel = JBLabel()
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

    internal val changeRows: List<String>
        get() = List(listModel.size()) { index -> listModel.getElementAt(index) }

    internal val hunkRows: List<String>
        get() = List(hunkModel.size()) { index -> hunkModel.getElementAt(index) }

    init {
        border = JBUI.Borders.empty(12)
        preferredSize = JBUI.size(520, 480)

        changeList.emptyText.text = "No file changes"
        changeList.visibleRowCount = 6
        changeList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        hunkList.emptyText.text = "No hunks"
        hunkList.visibleRowCount = 8
        hunkList.selectionMode = ListSelectionModel.SINGLE_SELECTION

        val details = JBPanel<JBPanel<*>>().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            alignmentX = LEFT_ALIGNMENT
            add(projectNameLabel)
            add(captureStateLabel)
            add(sessionLabel)
            add(changeCountLabel)
            add(progressLabel)
        }
        val buttons = JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(acceptButton)
            add(rejectButton)
            add(acceptFileButton)
            add(rejectFileButton)
            add(acceptSessionButton)
            add(rejectSessionButton)
            add(openButton)
            add(diffButton)
        }
        val body = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            add(details, BorderLayout.NORTH)
            add(JBScrollPane(changeList), BorderLayout.CENTER)
            val hunks = JBPanel<JBPanel<*>>(BorderLayout()).apply {
                add(JBScrollPane(hunkList), BorderLayout.CENTER)
                add(buttons, BorderLayout.SOUTH)
            }
            add(hunks, BorderLayout.SOUTH)
        }
        add(createToolbar(), BorderLayout.NORTH)
        add(body, BorderLayout.CENTER)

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
        val factory = DiffContentFactory.getInstance()
        val before = when (val baseline = change.baseline) {
            is FileContent.Absent -> factory.createEmpty()
            is FileContent.Text -> factory.create(project, baseline.text)
        }
        val after = when (val current = change.current) {
            is FileContent.Absent -> factory.createEmpty()
            is FileContent.Text -> factory.create(project, current.text)
        }
        val title = change.path.substringAfterLast('/')
        DiffManager.getInstance().showDiff(
            project,
            SimpleDiffRequest(title, before, after, "Baseline", "Current"),
        )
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

    private fun fileRow(change: FileChange): String {
        val pending = change.hunks.size
        val total = pending + change.reviewedHunks
        val hunks = if (total == 1) "1 hunk" else "$total hunks"
        return change.displayLabel(project.basePath) + "  $hunks, $pending pending"
    }

    private fun emptySnapshot(): SessionSnapshot {
        return project.service<ReviewSessionService>().snapshot()
    }

    companion object {
        private val log = logger<ReviewToolWindowPanel>()
    }
}
