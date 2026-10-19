package dev.local.aichangereviewer.editor

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ReviewHunk
import dev.local.aichangereviewer.session.ReviewResult
import dev.local.aichangereviewer.session.ReviewSessionService
import kotlin.math.abs

/**
 * Single entry point for review commands.
 *
 * Editor inlays, the editor banner, and the keymap actions all call these
 * methods, which call [ReviewSessionService]. Conflict checks and the
 * "Reject AI change" command stay on that service.
 */
internal object ReviewOperations {
    const val TOOL_WINDOW_ID: String = "AI Change Reviewer"

    fun editorFrom(event: AnActionEvent): Editor? {
        return event.getData(CommonDataKeys.EDITOR) ?: event.project?.let { selectedEditor(it) }
    }

    /** Virtual file from the data context. Safe to read from a BGT [com.intellij.openapi.actionSystem.AnAction.update]. */
    fun virtualFilePath(event: AnActionEvent): String? {
        return event.getData(CommonDataKeys.VIRTUAL_FILE)?.path
    }

    fun filePath(event: AnActionEvent): String? {
        return virtualFilePath(event) ?: editorFrom(event)?.virtualFile?.path
    }

    fun nearestAtCaret(project: Project, editor: Editor?): Pair<String, ReviewHunk>? {
        val service = project.service<ReviewSessionService>()
        if (service.state != CaptureState.CAPTURING || editor == null) {
            return null
        }
        val path = editor.virtualFile?.path ?: return null
        val hunks = service.changes.firstOrNull { it.path == path }?.hunks ?: return null
        val hunk = nearest(hunks, editor.caretModel.offset) ?: return null
        return path to hunk
    }

    fun pendingInFile(project: Project, path: String?): Boolean {
        if (path == null) {
            return false
        }
        val service = project.service<ReviewSessionService>()
        return service.state == CaptureState.CAPTURING &&
            service.changes.any { it.path == path && it.hunks.isNotEmpty() }
    }

    fun pendingInSession(project: Project): Boolean {
        val service = project.service<ReviewSessionService>()
        return service.state == CaptureState.CAPTURING && service.changes.any { it.hunks.isNotEmpty() }
    }

    fun acceptAtCaret(project: Project, editor: Editor?): ReviewResult? {
        val (path, hunk) = nearestAtCaret(project, editor) ?: return null
        return acceptHunk(project, path, hunk.id)
    }

    fun rejectAtCaret(project: Project, editor: Editor?): ReviewResult? {
        val (path, hunk) = nearestAtCaret(project, editor) ?: return null
        return rejectHunk(project, path, hunk.id)
    }

    fun showDiffAtCaret(project: Project, editor: Editor?) {
        val (path, _) = nearestAtCaret(project, editor) ?: return
        showDiff(project, path)
    }

    fun acceptHunk(project: Project, path: String, hunkId: String): ReviewResult {
        return project.service<ReviewSessionService>().acceptHunk(path, hunkId)
    }

    fun rejectHunk(project: Project, path: String, hunkId: String): ReviewResult {
        return project.service<ReviewSessionService>().rejectHunk(path, hunkId)
    }

    fun showDiff(project: Project, path: String) {
        val change = project.service<ReviewSessionService>().changes.firstOrNull { it.path == path } ?: return
        ReviewDiff.show(project, change)
    }

    fun acceptFile(project: Project, path: String): ReviewResult {
        return project.service<ReviewSessionService>().acceptFile(path)
    }

    fun rejectFile(project: Project, path: String): ReviewResult {
        return project.service<ReviewSessionService>().rejectFile(path)
    }

    fun acceptSession(project: Project): ReviewResult {
        return project.service<ReviewSessionService>().acceptSession()
    }

    fun rejectSession(project: Project): ReviewResult {
        return project.service<ReviewSessionService>().rejectSession()
    }

    fun next(project: Project) {
        ReviewNavigator.next(project)
    }

    fun previous(project: Project) {
        ReviewNavigator.previous(project)
    }

    fun openToolWindow(project: Project) {
        ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)?.activate(null, true)
    }

    /**
     * Pending hunk under [offset], or the closest pending hunk in this file.
     *
     * Distance is to the current range. An equal distance keeps the earlier hunk.
     */
    fun nearest(hunks: List<ReviewHunk>, offset: Int): ReviewHunk? {
        if (hunks.isEmpty()) {
            return null
        }
        return hunks.minWith(
            compareBy<ReviewHunk> { distance(it, offset) }
                .thenBy { it.startOffset2 }
                .thenBy { it.id },
        )
    }

    private fun selectedEditor(project: Project): Editor? {
        val selected = FileEditorManager.getInstance(project).selectedEditor as? TextEditor
        return selected?.editor
    }

    private fun distance(hunk: ReviewHunk, offset: Int): Int {
        if (PendingHunks.contains(hunk, offset)) {
            return 0
        }
        val start = hunk.startOffset2
        val end = if (hunk.endOffset2 > start) hunk.endOffset2 - 1 else start
        return if (offset < start) start - offset else abs(offset - end)
    }
}
