package dev.local.aichangereviewer.toolwindow

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import dev.local.aichangereviewer.actions.ReviewActionIds
import dev.local.aichangereviewer.session.CaptureStateListener
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.session.SessionListener
import dev.local.aichangereviewer.session.SessionSnapshot
import dev.local.aichangereviewer.session.label
import java.awt.BorderLayout
import javax.swing.BoxLayout
import javax.swing.DefaultListModel

/**
 * Native tool-window body: capture state, session id, and the files changed in this session.
 */
class ReviewToolWindowPanel(private val project: Project) : JBPanel<ReviewToolWindowPanel>(BorderLayout()), Disposable {

    private val projectNameLabel = JBLabel()
    private val captureStateLabel = JBLabel()
    private val sessionLabel = JBLabel()
    private val changeCountLabel = JBLabel()
    private val listModel = DefaultListModel<String>()
    private val changeList = JBList(listModel)
    private var disposed = false

    internal val projectNameText: String
        get() = projectNameLabel.text

    internal val captureStateText: String
        get() = captureStateLabel.text

    internal val sessionText: String
        get() = sessionLabel.text

    internal val changeCountText: String
        get() = changeCountLabel.text

    internal val changeRows: List<String>
        get() = List(listModel.size()) { index -> listModel.getElementAt(index) }

    init {
        border = JBUI.Borders.empty(12)
        preferredSize = JBUI.size(460, 360)

        changeList.emptyText.text = "No file changes"
        changeList.visibleRowCount = 12

        val details = JBPanel<JBPanel<*>>().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            alignmentX = LEFT_ALIGNMENT
            add(projectNameLabel)
            add(captureStateLabel)
            add(sessionLabel)
            add(changeCountLabel)
        }
        val body = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            add(details, BorderLayout.NORTH)
            add(JBScrollPane(changeList), BorderLayout.CENTER)
        }
        add(createToolbar(), BorderLayout.NORTH)
        add(body, BorderLayout.CENTER)

        val bus = project.messageBus.connect(this)
        bus.subscribe(
            ReviewSessionService.TOPIC,
            CaptureStateListener { renderLater(currentSnapshot()) },
        )
        bus.subscribe(
            ReviewSessionService.SESSION_TOPIC,
            SessionListener { snapshot -> renderLater(snapshot) },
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

    private fun currentSnapshot(): SessionSnapshot {
        return project.service<ReviewSessionService>().snapshot()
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
        projectNameLabel.text = "Project: ${project.name}"
        captureStateLabel.text = snapshot.state.label()
        sessionLabel.text = "Session: ${snapshot.sessionId ?: "(none)"}"
        changeCountLabel.text = "Changes: ${snapshot.changes.size}"
        listModel.clear()
        for (change in snapshot.changes) {
            listModel.addElement(change.displayLabel(project.basePath))
        }
    }

    companion object {
        private val log = logger<ReviewToolWindowPanel>()
    }
}
