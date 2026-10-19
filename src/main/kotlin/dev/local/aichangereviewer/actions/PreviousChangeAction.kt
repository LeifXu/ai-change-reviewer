package dev.local.aichangereviewer.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import dev.local.aichangereviewer.editor.ReviewOperations
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ReviewSessionService

class PreviousChangeAction : AnAction(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val service = event.getData(CommonDataKeys.PROJECT)?.service<ReviewSessionService>()
        val pending = service?.state == CaptureState.CAPTURING && service.changes.any { it.hunks.isNotEmpty() }
        event.presentation.isEnabledAndVisible = service != null
        event.presentation.isEnabled = pending
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.getData(CommonDataKeys.PROJECT) ?: return
        ReviewOperations.previous(project)
    }
}