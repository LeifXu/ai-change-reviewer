package dev.local.aichangereviewer.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.wm.ToolWindowManager
import dev.local.aichangereviewer.editor.ReviewOperations

private fun filePending(event: AnActionEvent): Boolean {
    val project = event.project ?: return false
    return ReviewOperations.pendingInFile(project, ReviewOperations.virtualFilePath(event))
}

/**
 * File and session review commands.
 *
 * [update] only reads the project service and the virtual file from the data
 * context, so it runs on the BGT. [actionPerformed] calls [ReviewOperations].
 */
class AcceptFileAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val project = event.project
        event.presentation.isEnabledAndVisible = project != null
        event.presentation.isEnabled = filePending(event)
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val path = ReviewOperations.filePath(event) ?: return
        ReviewOperations.acceptFile(project, path)
    }
}

class RejectFileAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val project = event.project
        event.presentation.isEnabledAndVisible = project != null
        event.presentation.isEnabled = filePending(event)
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val path = ReviewOperations.filePath(event) ?: return
        ReviewOperations.rejectFile(project, path)
    }
}

class AcceptSessionAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val project = event.project
        event.presentation.isEnabledAndVisible = project != null
        event.presentation.isEnabled = project != null && ReviewOperations.pendingInSession(project)
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        ReviewOperations.acceptSession(project)
    }
}

class RejectSessionAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val project = event.project
        event.presentation.isEnabledAndVisible = project != null
        event.presentation.isEnabled = project != null && ReviewOperations.pendingInSession(project)
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        ReviewOperations.rejectSession(project)
    }
}

class OpenReviewToolWindowAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val project = event.project
        val available = project != null &&
            ToolWindowManager.getInstance(project).getToolWindow(ReviewOperations.TOOL_WINDOW_ID) != null
        event.presentation.isEnabledAndVisible = available
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        ReviewOperations.openToolWindow(project)
    }
}
