package dev.local.aichangereviewer.editor

import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ReviewSessionService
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
        if (service.changes.none { it.path == file.path && it.hunks.isNotEmpty() }) {
            return null
        }
        return Function { editor ->
            val offset = (editor as? TextEditor)?.editor?.caretModel?.offset ?: 0
            val panel = EditorNotificationPanel(editor, EditorNotificationPanel.Status.Info)
            panel.text(bannerText(ReviewNavigator.progressLabel(project, file.path, offset)))
            panel.createActionLabel("Previous") { ReviewOperations.previous(project) }
            panel.createActionLabel("Next") { ReviewOperations.next(project) }
            panel.createActionLabel("Accept file") { ReviewOperations.acceptFile(project, file.path) }
            panel.createActionLabel("Reject file") { ReviewOperations.rejectFile(project, file.path) }
            panel
        }
    }

    private fun bannerText(progress: String): String {
        val parts = progress.split('/')
        if (parts.size == 2) {
            return "Hunk ${parts[0]} of ${parts[1]}"
        }
        return "Hunk $progress"
    }
}
