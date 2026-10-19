package dev.local.aichangereviewer.editor

import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ReviewSessionService
import java.util.function.Function
import javax.swing.JComponent

/**
 * Editor banner with pending-hunk progress and file-level review actions.
 *
 * Progress is the caret's position among pending hunks (`Review 2/5`), not the
 * tool window's reviewed/total ledger. Reject still edits only the Document;
 * when that document is unsaved the banner says so.
 *
 * The text goes through [EditorNotificationPanel.text] so the platform's
 * notification insets keep the whole caption on screen.
 */
class ReviewEditorBannerProvider : EditorNotificationProvider {
    override fun collectNotificationData(
        project: Project,
        file: VirtualFile,
    ): Function<FileEditor, JComponent?> {
        return Function { editor -> banner(project, file, editor) }
    }

    companion object {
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
            return ReviewBannerPanel(project, file.path, progress, unsaved, change.hunks.isNotEmpty())
        }
    }
}

internal class ReviewBannerPanel(
    project: Project,
    path: String,
    progress: String,
    unsaved: Boolean,
    filePending: Boolean,
) : EditorNotificationPanel(Status.Info) {
    init {
        text(caption(progress, unsaved))
        myTextLabel.name = ReviewEditorBannerProvider.PROGRESS_NAME
        action("Accept file", filePending) { project.service<ReviewSessionService>().acceptFile(path) }
        action("Reject file", filePending) { project.service<ReviewSessionService>().rejectFile(path) }
        action("Previous", true) { ReviewNavigator.previous(project) }
        action("Next", true) { ReviewNavigator.next(project) }
    }

    private fun action(label: String, enabled: Boolean, run: () -> Unit) {
        val link = createActionLabel(label, run)
        link.isEnabled = enabled
    }

    companion object {
        fun caption(progress: String, unsaved: Boolean): String {
            val shown = "Review $progress"
            return if (unsaved) "$shown · not saved" else shown
        }
    }
}
