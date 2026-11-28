package dev.local.aichangereviewer

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.local.aichangereviewer.session.ChangeFilter
import dev.local.aichangereviewer.session.ChangeKind
import dev.local.aichangereviewer.session.FileContent
import dev.local.aichangereviewer.session.HunkComputer
import dev.local.aichangereviewer.session.HunkKind
import dev.local.aichangereviewer.session.ReviewResult
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.toolwindow.ReviewToolWindowPanel
import java.io.File

class HunkReviewTest : BasePlatformTestCase() {

    private var localRoot: VirtualFile? = null
    private var localIoRoot: File? = null

    override fun setUp() {
        super.setUp()
        service().notificationDelayMillis = 0
        service().externalRefreshIntervalMillis = 0
        service().maxFileBytes = ChangeFilter.DEFAULT_MAX_FILE_BYTES
    }

    override fun tearDown() {
        try {
            if (!project.isDisposed) {
                service().stopCapture()
            }
            val root = localRoot
            if (root != null && !project.isDisposed) {
                WriteAction.run<Throwable> {
                    PsiTestUtil.removeContentEntry(module, root)
                }
            }
        } finally {
            localIoRoot?.deleteRecursively()
            localRoot = null
            localIoRoot = null
            super.tearDown()
        }
    }

    fun testHunksForAddDeleteModifyAndMultiple() {
        val modified = file("src/modify.txt", "alpha\nkeep\n")
        val inserted = file("src/insert.txt", "a\nc\n")
        val removed = file("src/remove.txt", "a\nb\nc\n")
        val several = file("src/several.txt", "alpha\nkeep-one\nbeta\nkeep-two\ngamma\n")

        service().startCapture()
        edit(modified, "ALPHA\nkeep\n")
        edit(inserted, "a\nb\nc\n")
        edit(removed, "a\nc\n")
        edit(several, "ALPHA\nkeep-one\nBETA\nkeep-two\nGAMMA\n")

        val modifyHunks = changeEnding("modify.txt").hunks
        assertEquals(1, modifyHunks.size)
        assertEquals(HunkKind.MODIFIED, modifyHunks.single().kind)
        assertTrue(modifyHunks.single().baselineText.contains("alpha"))
        assertTrue(modifyHunks.single().currentText.contains("ALPHA"))

        val insertHunks = changeEnding("insert.txt").hunks
        assertEquals(1, insertHunks.size)
        assertEquals(HunkKind.ADDED, insertHunks.single().kind)
        assertTrue(insertHunks.single().currentText.contains("b"))

        val removeHunks = changeEnding("remove.txt").hunks
        assertEquals(1, removeHunks.size)
        assertEquals(HunkKind.DELETED, removeHunks.single().kind)
        assertTrue(removeHunks.single().baselineText.contains("b"))

        val many = changeEnding("several.txt").hunks
        assertEquals(describe(many), 3, many.size)
        assertTrue(many.all { it.kind == HunkKind.MODIFIED })
        assertEquals(many.map { it.id }.toSet().size, many.size)
    }

    fun testCreatedAndDeletedFilesBecomeWholeHunks() {
        val anchor = localFile("src/anchor.txt", "anchor\n")
        val doomed = localFile("src/doomed.txt", "gone-body\n")
        service().startCapture()

        lateinit var created: VirtualFile
        writeVfs {
            created = anchor.parent.createChildData(this, "created.txt")
            VfsUtil.saveText(created, "created-body\n")
        }
        val createdChange = changeEnding("created.txt")
        assertEquals(ChangeKind.CREATED, createdChange.kind)
        assertTrue(createdChange.baseline is FileContent.Absent)
        assertTrue(createdChange.hunks.isNotEmpty())
        assertTrue(createdChange.hunks.all { it.kind == HunkKind.ADDED })

        assertNotNull(FileDocumentManager.getInstance().getDocument(doomed))
        writeVfs { doomed.delete(this) }
        val deletedChange = service().changes.single { it.path.endsWith("/doomed.txt") }
        assertEquals(ChangeKind.DELETED, deletedChange.kind)
        assertTrue(deletedChange.current is FileContent.Absent)
        assertTrue(deletedChange.hunks.isNotEmpty())
        assertTrue(deletedChange.hunks.all { it.kind == HunkKind.DELETED })
        assertTrue(deletedChange.hunks.any { it.baselineText.contains("gone-body") })
    }

    fun testCrlfAndTrailingNewline() {
        val crlf = HunkComputer.compute("left\r\nkeep\r\n", "left\nkeep\r\n")
        assertTrue(crlf.isEmpty())
        val bom = HunkComputer.compute("\uFEFFleft\nkeep\n", "left\nkeep\n")
        assertTrue(bom.isEmpty())
        val edited = HunkComputer.compute("left\r\nkeep\r\n", "left\r\nKEEP\r\n")
        assertEquals(1, edited.size)
        assertFalse(edited.single().baselineText.contains('\r') || edited.single().currentText.contains('\r'))
        assertTrue(edited.single().currentText.contains("KEEP"))
        assertFalse(edited.single().baselineText.contains("left"))

        val trailing = HunkComputer.compute("hello\n", "hello")
        assertFalse(trailing.isEmpty())
        assertEquals(trailing.map { it.id }, HunkComputer.compute("hello\n", "hello").map { it.id })

        val file = file("src/endings.txt", "hello\n")
        service().startCapture()
        edit(file, "hello")
        val hunks = changeEnding("endings.txt").hunks
        assertFalse(hunks.isEmpty())
        val again = HunkComputer.compute("hello\n", "hello")
        assertEquals(again.map { it.id }, hunks.map { it.id })
    }

    fun testStableIdsAfterUnrelatedEdit() {
        val file = file("src/stable.txt", "head\ngap\nalpha\nkeep\nbeta\ntail\n")
        service().startCapture()
        edit(file, "head\ngap\nALPHA\nkeep\nBETA\ntail\n")

        val original = changeEnding("stable.txt").hunks
        val alpha = original.single { it.currentText.contains("ALPHA") }
        val beta = original.single { it.currentText.contains("BETA") }

        edit(file, "HEAD\ngap\nALPHA\nkeep\nBETA\ntail\n")
        val shifted = changeEnding("stable.txt").hunks
        assertNotNull(shifted.singleOrNull { it.id == alpha.id })
        assertNotNull(shifted.singleOrNull { it.id == beta.id })
        assertTrue(shifted.any { it.currentText.contains("HEAD") })

        val accepted = service().acceptHunk(file.path, alpha.id)
        assertTrue(accepted is ReviewResult.Applied)
        edit(file, "HEAD\nGAP\nALPHA\nkeep\nBETA\ntail\n")

        val pending = changeEnding("stable.txt").hunks
        assertTrue(pending.none { it.id == alpha.id })
        assertNotNull(pending.singleOrNull { it.id == beta.id })
        assertTrue(service().progress.reviewed >= 1)
    }

    fun testAcceptRemovesHunkFromPendingWithoutWriting() {
        val file = file("src/accept.txt", "alpha\nkeep\nbeta\n")
        service().startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        val document = document(file)
        val before = document.text
        val hunks = changeEnding("accept.txt").hunks
        val alpha = hunks.single { it.currentText.contains("ALPHA") }
        val beta = hunks.single { it.currentText.contains("BETA") }

        val result = service().acceptHunk(file.path, alpha.id)

        assertTrue(result is ReviewResult.Applied)
        assertEquals(1, result.applied)
        assertEquals(before, document.text)
        val pending = changeEnding("accept.txt").hunks
        assertTrue(pending.none { it.id == alpha.id })
        assertNotNull(pending.singleOrNull { it.id == beta.id })
        assertEquals(1, service().progress.reviewed)
        assertEquals(2, service().progress.total)
    }

    fun testRejectRevertsOnlyThatHunk() {
        val file = file("src/reject-one.txt", "alpha\nkeep\nbeta\n")
        service().startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        val hunks = changeEnding("reject-one.txt").hunks
        val alpha = hunks.single { it.currentText.contains("ALPHA") }
        val beta = hunks.single { it.currentText.contains("BETA") }

        val result = service().rejectHunk(file.path, alpha.id)

        assertTrue(result is ReviewResult.Applied)
        val text = document(file).text
        assertTrue(text.contains("alpha"))
        assertFalse(text.contains("ALPHA"))
        assertTrue(text.contains("BETA"))
        val pending = changeEnding("reject-one.txt").hunks
        assertTrue(pending.none { it.id == alpha.id })
        assertNotNull(pending.singleOrNull { it.id == beta.id })
        assertEquals(1, service().progress.reviewed)
    }

    fun testRejectConflictWhenRegionWasEdited() {
        val file = file("src/conflict.txt", "alpha\nkeep\nbeta\n")
        service().startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        val alpha = changeEnding("conflict.txt").hunks.single { it.currentText.contains("ALPHA") }
        val document = document(file)
        WriteCommandAction.runWriteCommandAction(project) {
            document.replaceString(alpha.startOffset2, alpha.endOffset2, alpha.currentText + "X")
        }
        val afterManual = document.text

        val result = service().rejectHunk(file.path, alpha.id)

        assertTrue(result is ReviewResult.Conflict)
        assertEquals(0, result.applied)
        assertTrue((result as ReviewResult.Conflict).message.contains("conflict.txt"))
        assertEquals(afterManual, document.text)
    }

    fun testRejectExternalPythonFileDoesNotLogIdeErrors() {
        val original = "from contextlib import asynccontextmanager\n\n@asynccontextmanager\nasync def lifespan(app):\n    yield\n"
        val updated = original.replace("yield", "yield\n    app.state.ready = True")
        val logged = ArrayList<String>()
        val processor = object : LoggedErrorProcessor() {
            override fun processError(
                category: String,
                message: String,
                details: Array<String>,
                t: Throwable?,
            ): Set<LoggedErrorProcessor.Action> {
                logged.add(buildString {
                    append(category)
                    append(": ")
                    append(message)
                    if (t != null) {
                        append('\n')
                        append(t.stackTraceToString().lineSequence().take(6).joinToString("\n"))
                    }
                })
                return LoggedErrorProcessor.Action.NONE
            }
        }
        LoggedErrorProcessor.executeWith(processor, com.intellij.util.ThrowableRunnable<RuntimeException> {
            val closedFile = localBytes("app/core/closed.py", original.replace("\n", "\r\n").toByteArray())
            val openFile = localBytes("app/core/lifespan.py", original.replace("\n", "\r\n").toByteArray())
            val editor = FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, openFile, 0), true)
            assertNotNull(editor)
            service().startCapture()
            File(closedFile.path).writeBytes(updated.replace("\n", "\r\n").toByteArray())
            File(openFile.path).writeBytes(updated.replace("\n", "\r\n").toByteArray())
            writeVfs {
                closedFile.refresh(false, false)
                openFile.refresh(false, false)
            }
            service().requestExternalRefresh()
            val deadline = System.currentTimeMillis() + 15_000
            while (
                listOf(closedFile, openFile).any { file -> service().changes.none { it.path == file.path } } &&
                System.currentTimeMillis() < deadline
            ) {
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                Thread.sleep(20)
            }
            for (file in listOf(closedFile, openFile)) {
                val change = service().changes.single { it.path == file.path }
                assertTrue(describe(change.hunks), change.hunks.size == 1)
                val hunk = change.hunks.single()
                assertFalse(hunk.baselineText.contains('\r') || hunk.currentText.contains('\r'))
                assertTrue(hunk.currentText.contains("ready"))
                assertFalse(hunk.baselineText.contains("asynccontextmanager"))
                val panel = ReviewToolWindowPanel(project)
                disposeOnTearDown(panel)
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                var result: ReviewResult = ReviewResult.Conflict(0, "not run")
                ReadAction.run<RuntimeException> {
                    result = when (file) {
                        closedFile -> service().rejectFile(file.path)
                        else -> service().rejectHunk(file.path, hunk.id)
                    }
                }
                assertTrue(result.toString(), result is ReviewResult.Applied)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertFalse(editor!!.document.text.contains("ready"))
            assertFalse(editor.document.text.contains('\r'))
            assertTrue(service().changes.none { it.path == openFile.path && it.hunks.isNotEmpty() })
            assertTrue(service().changes.none { it.path == closedFile.path && it.hunks.isNotEmpty() })
        })
        assertTrue(logged.joinToString("\n"), logged.isEmpty())
    }

    fun testRejectIsUndoable() {
        val file = file("src/undo.txt", "alpha\nkeep\nbeta\n")
        service().startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file, 0), true)
        val fileEditor = FileEditorManager.getInstance(project).getSelectedEditor(file)
        assertNotNull(fileEditor)

        val hunks = changeEnding("undo.txt").hunks
        val alpha = hunks.single { it.currentText.contains("ALPHA") }
        val beta = hunks.single { it.currentText.contains("BETA") }
        val result = service().rejectHunk(file.path, alpha.id)
        assertTrue(result is ReviewResult.Applied)

        val document = document(file)
        assertTrue(document.text.contains("alpha"))
        assertFalse(document.text.contains("ALPHA"))
        assertTrue(document.text.contains("BETA"))

        val undo = UndoManager.getInstance(project)
        assertTrue(undo.isUndoAvailable(fileEditor))
        val name = undo.getUndoActionNameAndDescription(fileEditor)
        assertTrue(
            "Undo name was ${name.first} / ${name.second}",
            name.first.contains("Reject AI change") || name.second.contains("Reject AI change"),
        )
        undo.undo(fileEditor)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertTrue(document.text.contains("ALPHA"))
        assertTrue(document.text.contains("BETA"))
        val pending = changeEnding("undo.txt").hunks.map { it.id }
        assertTrue(pending.contains(alpha.id))
        assertTrue(pending.contains(beta.id))
        assertEquals(0, service().progress.reviewed)
    }

    fun testRejectAllStopsOnConflict() {
        val file = file("src/batch.txt", "alpha\nkeep-one\nbeta\nkeep-two\ngamma\n")
        service().startCapture()
        edit(file, "ALPHA\nkeep-one\nBETA\nkeep-two\nGAMMA\n")
        val hunks = changeEnding("batch.txt").hunks
        assertEquals(describe(hunks), 3, hunks.size)
        val middle = hunks.single { it.currentText.contains("BETA") }
        service().stopCapture()

        val document = document(file)
        WriteCommandAction.runWriteCommandAction(project) {
            document.replaceString(middle.startOffset2, middle.endOffset2, middle.currentText + "X")
        }

        val result = service().rejectFile(file.path)

        assertTrue(result is ReviewResult.Conflict)
        assertEquals(1, result.applied)
        val text = document.text
        assertTrue(text.contains("alpha"))
        assertFalse(text.contains("ALPHA"))
        assertTrue(text.contains("X"))
        assertTrue(text.contains("GAMMA"))
        assertFalse(text.contains("gamma"))
    }

    fun testProgressCounts() {
        val file = file("src/progress.txt", "alpha\nkeep\nbeta\n")
        service().startCapture()
        assertEquals(0, service().progress.reviewed)
        assertEquals(0, service().progress.total)

        edit(file, "ALPHA\nkeep\nBETA\n")
        val hunks = changeEnding("progress.txt").hunks
        val alpha = hunks.single { it.currentText.contains("ALPHA") }
        val beta = hunks.single { it.currentText.contains("BETA") }
        assertEquals(0, service().progress.reviewed)
        assertEquals(2, service().progress.total)

        assertTrue(service().acceptHunk(file.path, alpha.id) is ReviewResult.Applied)
        assertEquals(1, service().progress.reviewed)
        assertEquals(2, service().progress.total)
        assertEquals(1, service().progress.pending)

        assertTrue(service().rejectHunk(file.path, beta.id) is ReviewResult.Applied)
        assertEquals(2, service().progress.reviewed)
        assertEquals(2, service().progress.total)
        assertEquals(0, service().progress.pending)
    }

    fun testRejectCreatedFileDeletesItWhenContentIsUnchanged() {
        val anchor = localFile("src/anchor-created.txt", "anchor\n")
        service().startCapture()
        lateinit var created: VirtualFile
        writeVfs {
            created = anchor.parent.createChildData(this, "brand-new.txt")
            VfsUtil.saveText(created, "created-body\n")
        }
        val change = changeEnding("brand-new.txt")
        val parent = created.parent
        FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, created, 0), true)
        val result = service().rejectFile(change.path)

        assertTrue(result is ReviewResult.Applied)
        assertTrue(result.applied >= 1)
        assertFalse(created.isValid)
        assertFalse(File(created.path).exists())
        assertTrue(parent.isValid)
        assertTrue(parent.isDirectory)
        assertNull(FileEditorManager.getInstance(project).getSelectedEditor(created))
        assertTrue(service().changes.none { it.path == change.path })
    }

    fun testRejectCreatedClosedCrlfBomFileDeletesItCleanly() {
        val anchor = localFile("src/anchor-crlf-created.txt", "anchor\n")
        service().startCapture()
        lateinit var created: VirtualFile
        writeVfs {
            created = anchor.parent.createChildData(this, "brand-new-crlf.py")
            created.setBinaryContent("\uFEFFline1\r\nline2\r\n".toByteArray(Charsets.UTF_8))
        }
        assertNull(FileDocumentManager.getInstance().getCachedDocument(created))

        val change = changeEnding("brand-new-crlf.py")
        val result = service().rejectFile(change.path)

        assertTrue(result.toString(), result is ReviewResult.Applied)
        assertFalse(File(created.path).exists())
        assertFalse(created.isValid)
        assertTrue(service().changes.none { it.path == change.path })
    }

    fun testRejectDeletedFileRestoresOnlyWhenPathIsFree() {
        val file = localFile("src/restore.txt", "restore-me\n")
        val occupied = localFile("src/occupied.txt", "original\n")
        service().startCapture()
        val restorePath = file.path
        val occupiedPath = occupied.path
        assertNotNull(FileDocumentManager.getInstance().getDocument(file))
        assertNotNull(FileDocumentManager.getInstance().getDocument(occupied))
        writeVfs {
            file.delete(this)
            occupied.delete(this)
        }
        val restoreChange = service().changes.single { it.path == restorePath }
        val occupiedChange = service().changes.single { it.path == occupiedPath }
        val occupiedHunk = occupiedChange.hunks.single()
        service().stopCapture()

        File(occupiedPath).writeText("someone-else\n")
        LocalFileSystem.getInstance().refreshAndFindFileByIoFile(File(occupiedPath))

        val blocked = service().rejectHunk(occupiedPath, occupiedHunk.id)
        assertTrue(blocked is ReviewResult.Conflict)
        assertEquals(0, blocked.applied)
        assertEquals("someone-else\n", File(occupiedPath).readText())

        val restored = service().rejectHunk(restorePath, restoreChange.hunks.single().id)
        assertTrue(restored is ReviewResult.Applied)
        val revived = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(File(restorePath))
        assertNotNull(revived)
        assertTrue(revived!!.isValid)
        assertEquals("restore-me\n", document(revived).text)
    }

    fun testToolWindowShowsHunksAndProgress() {
        val file = file("src/listed-hunks.txt", "alpha\nkeep\n")
        val panel = ReviewToolWindowPanel(project)
        disposeOnTearDown(panel)

        service().startCapture()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        edit(file, "ALPHA\nkeep\n")
        service().flushPendingNotifications()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertEquals("Changes: 1", panel.changeCountText)
        assertEquals("Reviewed: 0/1", panel.progressText)
        assertTrue(panel.changeRows.any { row -> row.contains("listed-hunks.txt") && row.contains("MODIFIED") && row.contains("pending") })
        assertTrue(panel.hunkRows.any { row -> row.contains("MODIFIED") && row.contains("PENDING") && row.contains("ALPHA") })

        val hunk = service().changes.single().hunks.single()
        assertTrue(service().acceptHunk(file.path, hunk.id) is ReviewResult.Applied)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals("Reviewed: 1/1", panel.progressText)
    }

    private fun service(): ReviewSessionService = project.service()

    private fun file(path: String, text: String): VirtualFile {
        return myFixture.addFileToProject(path, text).virtualFile
    }

    private fun document(file: VirtualFile) = FileDocumentManager.getInstance().getDocument(file)!!

    private fun ensureLocalRoot(): VirtualFile {
        localRoot?.let { return it }
        val io = File(System.getProperty("java.io.tmpdir"), "acr-m2-${System.nanoTime()}")
        io.mkdirs()
        localIoRoot = io
        val root = WriteAction.compute<VirtualFile, Throwable> {
            val found = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(io)
            assertNotNull("Local content root was not created for ${io.path}", found)
            PsiTestUtil.addContentRoot(module, found!!)
            found
        }
        localRoot = root
        return root
    }

    private fun localBytes(relative: String, bytes: ByteArray): VirtualFile {
        val ioRoot = localIoRoot ?: run {
            ensureLocalRoot()
            localIoRoot!!
        }
        val io = File(ioRoot, relative)
        io.parentFile.mkdirs()
        io.writeBytes(bytes)
        return WriteAction.compute<VirtualFile, Throwable> {
            val found = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(io)
            assertNotNull("VFS did not see ${io.path}", found)
            found!!
        }
    }

    private fun localFile(relative: String, text: String): VirtualFile {
        val ioRoot = localIoRoot ?: run {
            ensureLocalRoot()
            localIoRoot!!
        }
        val io = File(ioRoot, relative)
        io.parentFile.mkdirs()
        io.writeText(text)
        return WriteAction.compute<VirtualFile, Throwable> {
            val found = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(io)
            assertNotNull("VFS did not see ${io.path}", found)
            found!!
        }
    }

    private fun edit(file: VirtualFile, text: String) {
        val document = document(file)
        WriteCommandAction.runWriteCommandAction(project) {
            document.setText(text)
        }
    }

    private fun writeVfs(block: () -> Unit) {
        WriteAction.run<Throwable>(block)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun changeEnding(suffix: String) = service().changes.single { it.path.endsWith("/$suffix") }

    private fun describe(hunks: List<dev.local.aichangereviewer.session.ReviewHunk>): String {
        return hunks.joinToString(" | ") { hunk ->
            "${hunk.kind} '${hunk.baselineText.replace("\n", "\\n")}' -> '${hunk.currentText.replace("\n", "\\n")}'"
        }
    }
}
