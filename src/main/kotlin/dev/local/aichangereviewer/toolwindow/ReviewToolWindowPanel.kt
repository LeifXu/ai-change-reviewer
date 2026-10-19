package dev.local.aichangereviewer.toolwindow

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.util.ui.JBUI
import dev.local.aichangereviewer.actions.ReviewActionIds
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.CaptureStateListener
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.session.label
import java.awt.BorderLayout
import javax.swing.BoxLayout

/**
 * Native tool-window body: project name, capture state, and the registered capture actions.
 */
class ReviewToolWindowPanel(private val project: Project) : JBPanel<ReviewToolWindowPanel>(BorderLayout()), Disposable {

    private val projectNameLabel = JBLabel()
    private val captureStateLabel = JBLabel()

    internal val projectNameText: String
        get() = projectNameLabel.text

    internal val captureStateText: String
        get() = captureStateLabel.text

    init {
        border = JBUI.Borders.empty(12)
        preferredSize = JBUI.size(320, 180)

        val details = JBPanel<JBPanel<*>>().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            alignmentX = LEFT_ALIGNMENT
            add(projectNameLabel)
            add(captureStateLabel)
        }
        add(details, BorderLayout.CENTER)
        add(createToolbar(), BorderLayout.NORTH)

        project.messageBus.connect(this).subscribe(
            ReviewSessionService.TOPIC,
            CaptureStateListener { state -> renderLater(state) },
        )
        render(project.service<ReviewSessionService>().state)
    }

    override fun dispose() {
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

    private fun renderLater(state: CaptureState) {
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) {
            render(state)
        } else {
            application.invokeLater {
                if (!Disposer.isDisposed(this)) {
                    render(state)
                }
            }
        }
    }

    private fun render(state: CaptureState) {
        projectNameLabel.text = "Project: ${project.name}"
        captureStateLabel.text = state.label()
    }

    companion object {
        private val log = logger<ReviewToolWindowPanel>()
    }
}
