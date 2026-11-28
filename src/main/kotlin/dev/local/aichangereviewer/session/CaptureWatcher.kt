package dev.local.aichangereviewer.session

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCopyEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import java.io.File
import java.io.IOException

/**
 * Document and VFS listeners for one capture session.
 *
 * The baseline is taken the first time a file is about to change, from the
 * pre-change Document text or the pre-change VFS bytes. That content is the
 * content at capture start, including uncommitted edits and unsaved buffers,
 * and files that never change are not read at all. Snapshotting the whole
 * project up front would stall Start on large trees and would still miss
 * editor buffers that have not been written to disk.
 *
 * The pre-change read is synchronous and size-limited, because the old bytes
 * are gone when the event returns. It does not parse or diff. The service
 * debounces listener notification so a burst of writes does not refresh the UI
 * on every event, and that refresh is not done on the EDT when the delay is
 * non-zero.
 */
internal class CaptureWatcher(
    private val project: Project,
    private val filter: ChangeFilter,
    private val model: ChangeModel,
    private val maxBytes: () -> Long,
    private val epoch: Int,
    private val currentEpoch: () -> Int,
    private val onActivity: () -> Unit,
) : BulkFileListener, DocumentListener {

    private val disposable: Disposable = Disposer.newDisposable("AI Change Reviewer capture listeners")
    private var stopped = false

    init {
        ApplicationManager.getApplication().messageBus.connect(disposable)
            .subscribe(VirtualFileManager.VFS_CHANGES, this)
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(this, disposable)
    }

    fun shutdown() {
        if (stopped) {
            return
        }
        stopped = true
        Disposer.dispose(disposable)
    }

    override fun beforeDocumentChange(event: DocumentEvent) {
        if (!isActive()) {
            return
        }
        val file = trackableFile(event.document) ?: return
        model.rememberBaseline(file.path, textContent(event.document.text))
    }

    override fun documentChanged(event: DocumentEvent) {
        if (!isActive()) {
            return
        }
        val document = event.document
        val file = FileDocumentManager.getInstance().getFile(document) ?: return
        if (document.textLength.toLong() > maxBytes()) {
            val noted = model.noteOversized(file.path)
            val removed = model.reject(file.path)
            if (noted || removed) {
                onActivity()
            }
            return
        }
        if (!filter.accepts(file)) {
            return
        }
        model.noteUserEdit(file.path, document.text)
        if (model.applyContent(file.path, textContent(document.text), System.currentTimeMillis())) {
            onActivity()
        }
    }

    override fun before(events: List<VFileEvent>) {
        if (!isActive()) {
            return
        }
        for (event in events) {
            guarded(event) { beforeEvent(event) }
        }
    }

    override fun after(events: List<VFileEvent>) {
        if (!isActive()) {
            return
        }
        var touched = false
        for (event in events) {
            val changed = guarded(event) { afterEvent(event) }
            if (changed == true) {
                touched = true
            }
        }
        if (touched) {
            onActivity()
        }
    }

    private fun beforeEvent(event: VFileEvent) {
        when (event) {
            is VFileContentChangeEvent -> rememberExisting(event.file)
            is VFileDeleteEvent -> rememberDelete(event)
            is VFileCreateEvent -> rememberCreate(event.parent, event.childName, event.isDirectory)
            is VFileCopyEvent -> rememberCreate(event.newParent, event.newChildName, isDirectory = false)
            is VFileMoveEvent -> if (!event.file.isDirectory) rememberExisting(event.file, event.oldPath)
            is VFilePropertyChangeEvent -> if (event.isRename && !event.file.isDirectory) {
                rememberExisting(event.file, event.oldPath)
            }
        }
    }

    private fun afterEvent(event: VFileEvent): Boolean {
        return when (event) {
            is VFileContentChangeEvent -> applyFileContent(event.file)
            is VFileDeleteEvent -> applyDelete(event)
            is VFileCreateEvent -> applyCreate(event.file, event.isDirectory)
            is VFileCopyEvent -> applyCreate(event.findCreatedFile(), isDirectory = false)
            is VFileMoveEvent -> applyRelocation(event.file, event.oldPath, event.newPath)
            is VFilePropertyChangeEvent -> if (event.isRename) {
                applyRelocation(event.file, event.oldPath, event.newPath)
            } else {
                false
            }
            else -> false
        }
    }

    private fun rememberCreate(parent: VirtualFile?, childName: String, isDirectory: Boolean) {
        if (isDirectory || parent == null || !filter.acceptsNewChild(parent, childName)) {
            return
        }
        model.rememberBaseline(childPath(parent, childName), FileContent.Absent)
    }

    private fun rememberDelete(event: VFileDeleteEvent) {
        val file = event.file
        if (isDirectory(file)) {
            return
        }
        val path = event.path
        val allowed = if (file.isValid) filter.accepts(file) else filter.acceptsUnreadable(path)
        if (!allowed) {
            return
        }
        // LocalFileSystem removes the bytes before before() runs, so a cached Document
        // is the remaining copy of the pre-delete text.
        val text = cachedDocumentText(file) ?: readText(file) ?: readLocalFile(path) ?: return
        model.rememberBaseline(path, text)
    }

    private fun rememberExisting(file: VirtualFile, path: String = file.path) {
        if (!filter.accepts(file)) {
            return
        }
        val text = readText(file) ?: return
        model.rememberBaseline(path, text)
    }

    private fun applyFileContent(file: VirtualFile): Boolean {
        if (file.isValid && file.length > maxBytes()) {
            val noted = model.noteOversized(file.path)
            return model.reject(file.path) || noted
        }
        if (!filter.accepts(file)) {
            return model.reject(file.path)
        }
        val content = currentContent(file) ?: return false
        return model.applyContent(file.path, content, System.currentTimeMillis())
    }

    private fun applyDelete(event: VFileDeleteEvent): Boolean {
        if (isDirectory(event.file)) {
            return markDeletedTree(event.path)
        }
        return model.applyContent(event.path, FileContent.Absent, System.currentTimeMillis())
    }

    private fun cachedDocumentText(file: VirtualFile): FileContent? {
        val document = FileDocumentManager.getInstance().getCachedDocument(file) ?: return null
        if (document.textLength.toLong() > maxBytes()) {
            return null
        }
        return textContent(document.text)
    }

    private fun markDeletedTree(directoryPath: String): Boolean {
        val tracked = model.copyChanges().filter { it.path == directoryPath || it.path.startsWith("$directoryPath/") }
        var touched = false
        for (change in tracked) {
            if (model.applyContent(change.path, FileContent.Absent, System.currentTimeMillis())) {
                touched = true
            }
        }
        return touched
    }

    private fun applyCreate(file: VirtualFile?, isDirectory: Boolean): Boolean {
        if (isDirectory || file == null || isDirectory(file)) {
            return false
        }
        if (!filter.accepts(file)) {
            return model.reject(file.path)
        }
        val content = currentContent(file) ?: FileContent.Text("")
        return model.applyContent(file.path, content, System.currentTimeMillis())
    }

    private fun applyRelocation(file: VirtualFile, oldPath: String, newPath: String): Boolean {
        if (isDirectory(file)) {
            return model.retargetPrefix(oldPath, newPath, System.currentTimeMillis())
        }
        if (!file.isValid || !filter.accepts(file)) {
            return model.reject(oldPath)
        }
        // A pure rename or move does not change bytes. If the pre-change read failed
        // (the VFS node is already detached), the file at the new path still has the
        // baseline content.
        val content = currentContent(file)
        if (content != null) {
            model.rememberBaseline(oldPath, content)
        }
        return model.applyRename(oldPath, newPath, System.currentTimeMillis())
    }

    private fun trackableFile(document: Document): VirtualFile? {
        if (document.textLength.toLong() > maxBytes()) {
            return null
        }
        val file = FileDocumentManager.getInstance().getFile(document) ?: return null
        if (!filter.accepts(file)) {
            return null
        }
        return file
    }

    private fun currentContent(file: VirtualFile): FileContent? {
        val unsaved = inRead {
            val manager = FileDocumentManager.getInstance()
            val cached = manager.getCachedDocument(file)
            if (cached != null && manager.isDocumentUnsaved(cached)) cached else null
        }
        if (unsaved != null) {
            if (unsaved.textLength.toLong() > maxBytes()) {
                return null
            }
            return textContent(unsaved.text)
        }
        return readText(file)
    }

    private fun readText(file: VirtualFile): FileContent? {
        if (file.isValid && file.length > maxBytes()) {
            return null
        }
        val fromVfs = if (file.isValid) {
            inRead {
                try {
                    textContent(VfsUtilCore.loadText(file).toString())
                } catch (failure: IOException) {
                    log.debug("Unable to read ${file.path} from VFS", failure)
                    null
                }
            }
        } else {
            null
        }
        if (fromVfs != null) {
            return fromVfs
        }
        // Delete and move events can detach the VFS node before before() runs.
        // The bytes are still the pre-change content when the local file is readable.
        return readLocalFile(file.path)
    }

    private fun textContent(raw: String): FileContent.Text = FileContent.Text(ReviewText.normalize(raw))

    private fun readLocalFile(path: String): FileContent? {
        val io = File(path)
        if (!io.isFile || io.length() > maxBytes()) {
            return null
        }
        return try {
            textContent(io.readText())
        } catch (failure: IOException) {
            log.debug("Unable to read $path from disk", failure)
            null
        }
    }

    private fun isDirectory(file: VirtualFile): Boolean {
        return try {
            file.isDirectory
        } catch (cancelled: ProcessCanceledException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private fun isActive(): Boolean {
        return !stopped && !project.isDisposed && currentEpoch() == epoch
    }

    private fun childPath(parent: VirtualFile, name: String): String {
        return parent.path.trimEnd('/') + "/" + name
    }

    private fun <T> guarded(event: VFileEvent, block: () -> T): T? {
        return try {
            block()
        } catch (cancelled: ProcessCanceledException) {
            throw cancelled
        } catch (failure: Exception) {
            log.debug("Capture listener skipped ${event.path}", failure)
            null
        }
    }

    private fun <T> inRead(block: () -> T): T {
        val application = ApplicationManager.getApplication()
        if (application.isReadAccessAllowed) {
            return block()
        }
        return ReadAction.computeBlocking<T, RuntimeException> { block() }
    }

    companion object {
        private val log = logger<CaptureWatcher>()
    }
}
