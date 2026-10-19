package dev.local.aichangereviewer.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAware
import dev.local.aichangereviewer.editor.ReviewOperations

/**
 * Accept, reject, and show diff for the hunk at the caret.
 *
 * [update] reads the caret, so it runs on the EDT. The command itself goes
 * through [ReviewOperations], the same path as the inline buttons.
 */
class AcceptChangeAtCaretAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(event: AnActionEvent) {
        val project = event.project
        val applicable = project != null && ReviewOperations.nearestAtCaret(project, ReviewOperations.editorFrom(event)) != null
        event.presentation.isEnabledAndVisible = project != null
        event.presentation.isEnabled = applicable
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        ReviewOperations.acceptAtCaret(project, ReviewOperations.editorFrom(event))
    }
}

class RejectChangeAtCaretAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(event: AnActionEvent) {
        val project = event.project
        val applicable = project != null && ReviewOperations.nearestAtCaret(project, ReviewOperations.editorFrom(event)) != null
        event.presentation.isEnabledAndVisible = project != null
        event.presentation.isEnabled = applicable
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        ReviewOperations.rejectAtCaret(project, ReviewOperations.editorFrom(event))
    }
}

class ShowDiffAtCaretAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

    override fun update(event: AnActionEvent) {
        val project = event.project
        val applicable = project != null && ReviewOperations.nearestAtCaret(project, ReviewOperations.editorFrom(event)) != null
        event.presentation.isEnabledAndVisible = project != null
        event.presentation.isEnabled = applicable
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        ReviewOperations.showDiffAtCaret(project, ReviewOperations.editorFrom(event))
    }
}
