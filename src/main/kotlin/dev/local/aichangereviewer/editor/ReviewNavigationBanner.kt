package dev.local.aichangereviewer.editor

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ReviewSessionService
import com.intellij.openapi.components.service
import java.util.function.Function
import javax.swing.JComponent

/**
 * Official editor banner for hunk navigation. It is not a layered-pane overlay,
 * so editor layout cannot resize it on every pass.
 */
internal class ReviewNavigationBanner : EditorNotificationProvider, DumbAware {
    override fun collectNotificationData(
        project: Project,
        file: VirtualFile,
    ): Function<in FileEditor, out JComponent?>? {
        val service = project.service<ReviewSessionService>()
        if (service.state != CaptureState.CAPTURING) {
            return null
        }
        val change = service.changes.firstOrNull { it.path == file.path && it.hunks.isNotEmpty() } ?: return null
        val pending = change.hunks.size
        return Function {
            val panel = EditorNotificationPanel(it, EditorNotificationPanel.Status.Info)
            panel.text("Change 1 of $pending")
            panel.createActionLabel("Previous") { ReviewOperations.previous(project) }
            panel.createActionLabel("Next") { ReviewOperations.next(project) }
            panel
        }
    }
}
