package dev.local.aichangereviewer.editor

import com.intellij.openapi.components.service
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.ui.EditorNotifications
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.session.SessionFiles

/**
 * Moves the caret between pending hunks, including across files.
 *
 * Shortcuts are Alt+Page Down and Alt+Page Up. Alt+Shift+Up and Alt+Shift+Down
 * already move the current line, so they are not reused.
 *
 * Navigation is available while capturing. Stopping the session clears the editor
 * markers; the tool window still lists the hunks and can open them.
 */
internal object ReviewNavigator {
    fun next(project: Project): PendingLocation? = move(project, 1)

    fun previous(project: Project): PendingLocation? = move(project, -1)

    fun progressLabel(project: Project, path: String?, offset: Int): String {
        val locations = pending(project)
        val index = PendingHunks.currentIndex(locations, path, offset)
        return PendingHunks.progressText(index, locations.size)
    }

    fun progressLabel(project: Project): String {
        val editor = selectedEditor(project)
        val path = editor?.virtualFile?.path
        val offset = editor?.caretModel?.offset ?: 0
        return progressLabel(project, path, offset)
    }

    private fun selectedEditor(project: Project): Editor? {
        val selected = FileEditorManager.getInstance(project).selectedEditor as? TextEditor
        return selected?.editor
    }

    private fun pending(project: Project): List<PendingLocation> {
        val service = project.service<ReviewSessionService>()
        if (service.state != CaptureState.CAPTURING) {
            return emptyList()
        }
        return PendingHunks.ordered(service.changes)
    }

    private fun move(project: Project, delta: Int): PendingLocation? {
        val locations = pending(project)
        if (locations.isEmpty()) {
            return null
        }
        val editor = selectedEditor(project)
        val path = editor?.virtualFile?.path
        val offset = editor?.caretModel?.offset ?: 0
        var index = PendingHunks.stepIndex(locations, path, offset, delta)
        if (index < 0) {
            return null
        }
        val direction = if (delta >= 0) 1 else -1
        repeat(locations.size) {
            val candidate = locations[index]
            if (SessionFiles.find(candidate.path) != null) {
                reveal(project, candidate)
                return candidate
            }
            index = wrap(index + direction, locations.size)
        }
        return null
    }

    private fun wrap(value: Int, size: Int): Int {
        val mod = value % size
        return if (mod < 0) mod + size else mod
    }

    private fun reveal(project: Project, location: PendingLocation) {
        val file = SessionFiles.find(location.path) ?: return
        val line = location.hunk.startLine2.coerceAtLeast(0)
        val opened = FileEditorManager.getInstance(project).openTextEditor(
            OpenFileDescriptor(project, file, line, 0),
            true,
        ) ?: return
        val offset = location.hunk.startOffset2.coerceIn(0, opened.document.textLength)
        opened.caretModel.moveToOffset(offset)
        val landed = opened.offsetToLogicalPosition(offset)
        val scrolling = opened.scrollingModel
        if (MotionGate.smoothScroll(project)) {
            scrolling.enableAnimation()
        } else {
            scrolling.disableAnimation()
        }
        scrolling.scrollTo(LogicalPosition(landed.line, 0), ScrollType.CENTER)
        project.service<EditorReviewHost>().pulse(opened, location.hunk.id)
        EditorNotifications.getInstance(project).updateAllNotifications()
    }
}
