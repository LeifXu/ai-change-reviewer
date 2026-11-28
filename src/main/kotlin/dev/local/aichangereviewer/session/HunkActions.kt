package dev.local.aichangereviewer.session

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.Computable
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import java.io.File
import java.io.IOException

/**
 * Accept and reject for one hunk, one file, or the whole session.
 *
 * Accept keeps the current file bytes and advances the baseline across that hunk, so the
 * region is no longer a change. Reject writes only that hunk's baseline text back through
 * the Document, inside one undoable command named [REJECT_COMMAND_NAME], then saves that
 * document with [FileDocumentManager.saveDocument]. Undo restores the editor text and
 * leaves the document modified against the saved file.
 *
 * A reject writes nothing unless the live text in the hunk range is still exactly the
 * text the hunk was computed from. Batch actions walk the hunks that were pending when
 * the action started and stop at the first conflict.
 *
 * Rejecting every hunk of a file created in the session deletes that file through the
 * VFS when its bytes still equal the text recorded at creation. The deletion runs inside
 * the same command name. The platform does not undo a VFS delete with that command;
 * Local History is the recovery path. A later user edit raises a conflict and keeps the file.
 * Rejecting a deleted file recreates it only when the path is empty.
 */
internal class HunkActions(
    private val project: Project,
    private val model: ChangeModel,
) {
    fun acceptHunk(path: String, hunkId: String): ReviewResult {
        val located = locate(path, hunkId) ?: return missing(path)
        val baselineText = located.change.baseline.textOrEmpty()
        if (!baselineRangeMatches(baselineText, located.hunk)) {
            return missing(path)
        }
        model.syncContent(path, located.live, System.currentTimeMillis())
        val hunk = model.findHunk(path, hunkId) ?: return missing(path)
        val spliced = splice(baselineText, hunk)
        val newBaseline = acceptedBaseline(located.change, spliced)
        var rolledBack = false
        model.withReviewToken(path, hunkId, HunkStatus.ACCEPTED) {
            val now = System.currentTimeMillis()
            model.advanceBaseline(path, newBaseline, now)
            if (model.findHunk(path, hunkId) != null) {
                model.advanceBaseline(path, located.change.baseline, now)
                rolledBack = true
            }
        }
        if (rolledBack) {
            return conflict(path, "The hunk could not be accepted. Nothing was changed.")
        }
        return ReviewResult.Applied(1)
    }

    fun rejectHunk(path: String, hunkId: String): ReviewResult {
        val recorded = model.change(path) ?: return missing(path)
        if (recorded.kind == ChangeKind.CREATED &&
            model.hunkIds(path).size == 1 &&
            model.hunkIds(path).single() == hunkId &&
            canDeleteCreated(path)
        ) {
            return deleteCreated(path)
        }
        if (recorded.current is FileContent.Absent) {
            val live = liveContent(path)
            if (live !is FileContent.Absent) {
                return conflict(path, PATH_OCCUPIED)
            }
            val hunk = HunkComputer.compute(recorded.baseline.textOrEmpty(), "")
                .firstOrNull { it.id == hunkId }
                ?: return missing(path)
            return restoreDeleted(path, hunkId, Located(recorded, hunk, live))
        }
        val located = locate(path, hunkId) ?: return missing(path)
        val file = SessionFiles.find(path)
            ?: return conflict(path, "The file is missing. Nothing was changed.")
        val document = readDocument(file)
            ?: return conflict(path, "The file has no document. Nothing was changed.")
        val blocked = documentBlock(document)
        if (blocked != null) {
            return conflict(path, blocked)
        }
        if (!currentRangeMatches(document.text, located.hunk)) {
            return conflict(path, REGION_MISMATCH)
        }
        val psi = findPsi(file)
        var aborted: String? = null
        model.withReviewToken(path, hunkId, HunkStatus.REJECTED) {
            WriteCommandAction.runWriteCommandAction(project, REJECT_COMMAND_NAME, null, Runnable {
                val text = document.text
                val fresh = HunkComputer.compute(located.change.baseline.textOrEmpty(), text)
                    .firstOrNull { it.id == hunkId }
                if (fresh == null || !currentRangeMatches(text, fresh)) {
                    aborted = REGION_MISMATCH
                    return@Runnable
                }
                document.replaceString(
                    fresh.startOffset2,
                    fresh.endOffset2,
                    ReviewText.normalize(fresh.baselineText),
                )
            }, *psiArray(psi))
            if (aborted == null) {
                model.syncContent(path, FileContent.Text(ReviewText.normalize(document.text)), System.currentTimeMillis())
            } else {
                model.unmarkReviewed(path, hunkId)
            }
        }
        val failure = aborted
        if (failure != null) {
            return conflict(path, failure)
        }
        return ReviewResult.Applied(1, saveAfterReject(document))
    }

    fun acceptFile(path: String): ReviewResult = applyAll(model.hunkIds(path)) { id -> acceptHunk(path, id) }

    fun rejectFile(path: String): ReviewResult {
        val change = model.change(path) ?: return missing(path)
        if (change.kind == ChangeKind.CREATED) {
            if (!canDeleteCreated(path)) {
                return conflict(path, CREATED_DIVERGED)
            }
            return deleteCreated(path)
        }
        return applyAll(model.hunkIds(path)) { id -> rejectHunk(path, id) }
    }

    fun acceptSession(): ReviewResult = applyPlan(model.pendingPlan()) { path, id -> acceptHunk(path, id) }

    fun rejectSession(): ReviewResult {
        var applied = 0
        var notice: String? = null
        val handledCreated = HashSet<String>()
        for ((path, id) in model.pendingPlan()) {
            val change = model.change(path) ?: continue
            if (change.kind == ChangeKind.CREATED) {
                if (path in handledCreated) {
                    continue
                }
                handledCreated.add(path)
                if (!canDeleteCreated(path)) {
                    return stop(applied, conflict(path, CREATED_DIVERGED).message)
                }
                when (val result = deleteCreated(path)) {
                    is ReviewResult.Applied -> applied += result.applied
                    is ReviewResult.Conflict -> return stop(applied, result.message)
                }
                continue
            }
            when (val result = rejectHunk(path, id)) {
                is ReviewResult.Applied -> {
                    applied += result.applied
                    if (result.notice != null) {
                        notice = result.notice
                    }
                }
                is ReviewResult.Conflict -> return stop(applied, result.message)
            }
        }
        return ReviewResult.Applied(applied, notice)
    }

    private fun restoreDeleted(path: String, hunkId: String, located: Located): ReviewResult {
        val text = located.hunk.baselineText
        val io = File(path)
        if (io.exists()) {
            return conflict(path, PATH_OCCUPIED)
        }
        val parentPath = io.parent
            ?: return conflict(path, "The parent directory is missing. Nothing was changed.")
        val parent = LocalFileSystem.getInstance().findFileByPath(parentPath)
            ?: return conflict(path, "The parent directory is missing. Nothing was changed.")
        if (!parent.isDirectory || parent.findChild(io.name) != null) {
            return conflict(path, PATH_OCCUPIED)
        }
        var aborted: String? = null
        var restored: String? = null
        model.withReviewToken(path, hunkId, HunkStatus.REJECTED) {
            WriteCommandAction.runWriteCommandAction(project, REJECT_COMMAND_NAME, null, Runnable {
                if (io.exists() || parent.findChild(io.name) != null) {
                    aborted = PATH_OCCUPIED
                    return@Runnable
                }
                val created = parent.createChildData(project, io.name)
                val document = FileDocumentManager.getInstance().getDocument(created)
                if (document == null || !document.isWritable) {
                    created.delete(project)
                    aborted = "The deleted file could not be restored. Nothing was changed."
                    return@Runnable
                }
                document.setText(ReviewText.normalize(text))
                restored = document.text
            })
            val restoredText = restored
            if (aborted == null && restoredText != null) {
                model.syncContent(path, FileContent.Text(ReviewText.normalize(restoredText)), System.currentTimeMillis())
            } else {
                model.unmarkReviewed(path, hunkId)
            }
        }
        val failure = aborted
        if (failure != null) {
            return conflict(path, failure)
        }
        val revived = SessionFiles.find(path)
        val document = revived?.let { readDocument(it) }
        val notice = if (document == null) null else saveAfterReject(document)
        return ReviewResult.Applied(1, notice)
    }

    private fun deleteCreated(path: String): ReviewResult {
        val change = model.change(path) ?: return missing(path)
        if (!canDeleteCreated(path)) {
            return conflict(path, CREATED_DIVERGED)
        }
        val file = SessionFiles.find(path)
            ?: return conflict(path, "The file is missing. Nothing was changed.")
        if (file.isDirectory) {
            return conflict(path, "Directories are not deleted.")
        }
        val snapshot = model.createdSnapshot(path) ?: return conflict(path, CREATED_DIVERGED)
        val ids = model.hunkIds(path)
        var aborted: String? = null
        model.markReviewed(path, ids, HunkStatus.REJECTED)
        WriteCommandAction.runWriteCommandAction(project, REJECT_COMMAND_NAME, null, Runnable {
            val current = SessionFiles.find(path)
            if (current == null || !current.isValid || current.isDirectory) {
                aborted = "The file is missing. Nothing was changed."
                return@Runnable
            }
            val document = FileDocumentManager.getInstance().getDocument(current)
            val rawText = document?.text ?: try {
                VfsUtilCore.loadText(current)
            } catch (_: IOException) {
                null
            }
            val text = rawText?.let { ReviewText.normalize(it) }
            if (text != snapshot) {
                aborted = CREATED_DIVERGED
                return@Runnable
            }
            FileEditorManager.getInstance(project).closeFile(current)
            try {
                current.delete(project)
            } catch (cancelled: ProcessCanceledException) {
                throw cancelled
            } catch (failure: Exception) {
                aborted = "The file could not be deleted. ${failure.message ?: "Nothing was changed."}"
            }
        })
        val failure = aborted
        if (failure != null) {
            ids.forEach { model.unmarkReviewed(path, it) }
            return conflict(path, failure)
        }
        model.syncContent(path, FileContent.Absent, System.currentTimeMillis())
        if (change.hunks.isEmpty() && ids.isEmpty()) {
            return ReviewResult.Applied(1)
        }
        return ReviewResult.Applied(ids.size.coerceAtLeast(1))
    }

    private fun canDeleteCreated(path: String): Boolean {
        val change = model.change(path) ?: return false
        if (change.kind != ChangeKind.CREATED || change.baseline !is FileContent.Absent) {
            return false
        }
        if (model.wasUserEdited(path)) {
            return false
        }
        val snapshot = model.createdSnapshot(path) ?: return false
        if (change.current.textOrEmpty() != snapshot) {
            return false
        }
        return liveContent(path).textOrEmpty() == snapshot
    }

    private fun saveAfterReject(document: Document): String? {
        return try {
            val manager = FileDocumentManager.getInstance()
            if (!manager.isDocumentUnsaved(document)) {
                return null
            }
            WriteAction.run<Exception> {
                manager.saveDocument(document)
            }
            if (manager.isDocumentUnsaved(document)) SAVE_FAILED else null
        } catch (cancelled: ProcessCanceledException) {
            throw cancelled
        } catch (failure: Exception) {
            val detail = failure.message?.take(160)?.trim().orEmpty()
            if (detail.isEmpty()) SAVE_FAILED else "$SAVE_FAILED $detail"
        }
    }

    private fun applyAll(ids: List<String>, action: (String) -> ReviewResult): ReviewResult {
        if (ids.isEmpty()) {
            return ReviewResult.Applied(0)
        }
        var applied = 0
        var notice: String? = null
        for (id in ids) {
            when (val result = action(id)) {
                is ReviewResult.Applied -> {
                    applied += result.applied
                    if (result.notice != null) {
                        notice = result.notice
                    }
                }
                is ReviewResult.Conflict -> return stop(applied, result.message)
            }
        }
        return ReviewResult.Applied(applied, notice)
    }

    private fun applyPlan(
        plan: List<Pair<String, String>>,
        action: (String, String) -> ReviewResult,
    ): ReviewResult {
        if (plan.isEmpty()) {
            return ReviewResult.Applied(0)
        }
        var applied = 0
        var notice: String? = null
        for ((path, id) in plan) {
            when (val result = action(path, id)) {
                is ReviewResult.Applied -> {
                    applied += result.applied
                    if (result.notice != null) {
                        notice = result.notice
                    }
                }
                is ReviewResult.Conflict -> return stop(applied, result.message)
            }
        }
        return ReviewResult.Applied(applied, notice)
    }

    private fun stop(applied: Int, message: String): ReviewResult.Conflict {
        if (applied == 0) {
            return ReviewResult.Conflict(0, message)
        }
        return ReviewResult.Conflict(applied, "Applied $applied change(s), then stopped. $message")
    }

    private fun locate(path: String, hunkId: String): Located? {
        val change = model.change(path) ?: return null
        val live = liveContent(path)
        val hunk = HunkComputer.compute(change.baseline.textOrEmpty(), live.textOrEmpty())
            .firstOrNull { it.id == hunkId }
            ?: return null
        if (!currentRangeMatches(live.textOrEmpty(), hunk) || !baselineRangeMatches(change.baseline.textOrEmpty(), hunk)) {
            return null
        }
        return Located(change, hunk, live)
    }

    private fun liveContent(path: String): FileContent {
        val file = SessionFiles.find(path)
        if (file == null || !file.isValid || file.isDirectory) {
            return FileContent.Absent
        }
        return inRead {
            val document = FileDocumentManager.getInstance().getDocument(file)
            if (document != null) {
                FileContent.Text(ReviewText.normalize(document.text))
            } else {
                try {
                    FileContent.Text(ReviewText.normalize(VfsUtilCore.loadText(file)))
                } catch (_: IOException) {
                    FileContent.Absent
                }
            }
        }
    }

    private fun readDocument(file: VirtualFile): Document? {
        return inRead { FileDocumentManager.getInstance().getDocument(file) }
    }

    private fun findPsi(file: VirtualFile): PsiFile? {
        return inRead { PsiManager.getInstance(project).findFile(file) }
    }

    private fun <T> inRead(block: () -> T): T = inReadAction(block)

    private fun documentBlock(document: Document): String? {
        if (document.isInBulkUpdate) {
            return "The document is in a conflicting state. Nothing was changed."
        }
        if (!document.isWritable) {
            return "The document is not writable. Nothing was changed."
        }
        return null
    }

    private fun acceptedBaseline(change: FileChange, spliced: String): FileContent {
        if (change.current is FileContent.Absent && spliced.isEmpty()) {
            return FileContent.Absent
        }
        return FileContent.Text(spliced)
    }

    private fun splice(baseline: String, hunk: ReviewHunk): String {
        return baseline.substring(0, hunk.startOffset1) + hunk.currentText + baseline.substring(hunk.endOffset1)
    }

    private fun currentRangeMatches(text: String, hunk: ReviewHunk): Boolean {
        if (!rangeIn(text, hunk.startOffset2, hunk.endOffset2)) {
            return false
        }
        return text.substring(hunk.startOffset2, hunk.endOffset2) == hunk.currentText
    }

    private fun baselineRangeMatches(text: String, hunk: ReviewHunk): Boolean {
        if (!rangeIn(text, hunk.startOffset1, hunk.endOffset1)) {
            return false
        }
        return text.substring(hunk.startOffset1, hunk.endOffset1) == hunk.baselineText
    }

    private fun rangeIn(text: String, start: Int, end: Int): Boolean {
        return start in 0..text.length && end in start..text.length
    }

    private fun psiArray(psi: PsiFile?): Array<PsiFile> {
        return if (psi == null) emptyArray() else arrayOf(psi)
    }

    private fun missing(path: String): ReviewResult.Conflict {
        return conflict(path, "This change no longer matches the file. Nothing was changed.")
    }

    private fun conflict(path: String, detail: String): ReviewResult.Conflict {
        val name = File(path).name
        return ReviewResult.Conflict(0, "$name: $detail")
    }

    private data class Located(val change: FileChange, val hunk: ReviewHunk, val live: FileContent)

    companion object {
        const val REJECT_COMMAND_NAME: String = "Reject AI change"
        private const val REGION_MISMATCH =
            "The text in this region no longer matches the detected change. Nothing was changed."
        private const val PATH_OCCUPIED =
            "The path is not free, so the deleted file was not restored. Nothing was changed."
        private const val CREATED_DIVERGED =
            "The file was edited after it was created, so it was not deleted."
        private const val SAVE_FAILED =
            "Rejected in the editor, but the file could not be saved. The editor still has the rejected text."
    }
}
