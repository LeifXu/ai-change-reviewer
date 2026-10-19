package dev.local.aichangereviewer.editor

import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ReviewSessionService
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.util.function.Function
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Editor banner with pending-hunk progress and file-level review actions.
 *
 * Progress is the caret's position among pending hunks (`2/5`), not the
 * tool window's reviewed/total ledger. Reject still edits only the Document;
 * when that document is unsaved the banner says so.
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
) : JBPanel<ReviewBannerPanel>(BorderLayout()) {
    private val progressLabel = JBLabel(label(progress, unsaved))

    init {
        progressLabel.name = ReviewEditorBannerProvider.PROGRESS_NAME
        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
        actions.add(button("Accept file", filePending) { project.service<ReviewSessionService>().acceptFile(path) })
        actions.add(button("Reject file", filePending) { project.service<ReviewSessionService>().rejectFile(path) })
        actions.add(button("Previous", true) { ReviewNavigator.previous(project) })
        actions.add(button("Next", true) { ReviewNavigator.next(project) })
        add(progressLabel, BorderLayout.WEST)
        add(actions, BorderLayout.CENTER)
    }

    private fun label(progress: String, unsaved: Boolean): String {
        return if (unsaved) "$progress · not saved" else progress
    }

    private fun button(text: String, enabled: Boolean, action: () -> Unit): JButton {
        return JButton(text).apply {
            isEnabled = enabled
            addActionListener { action() }
        }
    }
}
