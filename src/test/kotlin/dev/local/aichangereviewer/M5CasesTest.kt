package dev.local.aichangereviewer

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.local.aichangereviewer.external.TurnCoordinator
import dev.local.aichangereviewer.external.TurnOutcome
import dev.local.aichangereviewer.external.TurnPayload
import dev.local.aichangereviewer.session.ChangeFilter
import dev.local.aichangereviewer.session.ChangeKind
import dev.local.aichangereviewer.session.FileContent
import dev.local.aichangereviewer.session.PathKeys
import dev.local.aichangereviewer.session.ReviewResult
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.session.SessionFiles
import java.io.File

class M5CasesTest : BasePlatformTestCase() {
    private var localRoot: VirtualFile? = null
    private var localIoRoot: File? = null

    override fun setUp() {
        super.setUp()
        val service = service()
        service.notificationDelayMillis = 0
        service.externalRefreshIntervalMillis = 0
        service.maxFileBytes = ChangeFilter.DEFAULT_MAX_FILE_BYTES
        service.asyncDiffMinChars = dev.local.aichangereviewer.session.ChangeModel.DEFAULT_ASYNC_DIFF_CHARS
    }

    override fun tearDown() {
        try {
            if (!project.isDisposed) {
                service().stopCapture()
            }
            val root = localRoot
            if (root != null && !project.isDisposed) {
                WriteAction.run<Throwable> { PsiTestUtil.removeContentEntry(module, root) }
            }
        } finally {
            localIoRoot?.deleteRecursively()
            localRoot = null
            localIoRoot = null
            super.tearDown()
        }
    }

    fun testPathKeysFoldSlashesAndWindowsCase() {
        assertTrue(PathKeys.equivalent("C:\\Work\\App", "c:/work/app", caseInsensitive = true))
        assertTrue(PathKeys.equivalent("/tmp/app/file.txt", "\\tmp\\app\\file.txt", caseInsensitive = false))
        assertFalse(PathKeys.equivalent("/Tmp/App", "/tmp/app", caseInsensitive = false))
        assertFalse(PathKeys.equivalent("C:/Work/App", "C:/Work/App2", caseInsensitive = true))

        val file = localFile("src/Case.txt", "body")
        val found = SessionFiles.find(file.path.replace("/", "\\"))
        assertNotNull(found)
        assertEquals(file.path, found!!.path)
    }

    fun testUserEditInsideCreatedFileBlocksDeletion() {
        val anchor = localFile("src/anchor.txt", "anchor\n")
        service().startCapture()
        lateinit var created: VirtualFile
        writeVfs {
            created = anchor.parent.createChildData(this, "made.txt")
            VfsUtil.saveText(created, "created-body\n")
        }
        val document = document(created)
        WriteCommandAction.runWriteCommandAction(project) {
            document.setText("created-body\nuser\n")
        }
        val result = service().rejectFile(created.path)
        assertTrue(result is ReviewResult.Conflict)
        assertEquals(0, result.applied)
        assertTrue((result as ReviewResult.Conflict).message.contains("not deleted"))
        assertTrue(created.isValid)
        assertTrue(File(created.path).exists())
        assertEquals("created-body\nuser\n", document.text)
    }

    fun testAgentEditAfterPartialReviewKeepsTheAcceptedHunk() {
        val file = localFile("src/again.txt", "alpha\nkeep\nbeta\n")
        service().startCapture()
        writeVfs { VfsUtil.saveText(file, "ALPHA\nkeep\nBETA\n") }
        val hunks = changeEnding("again.txt").hunks
        val alpha = hunks.single { it.currentText.contains("ALPHA") }
        val beta = hunks.single { it.currentText.contains("BETA") }
        assertTrue(service().acceptHunk(file.path, alpha.id) is ReviewResult.Applied)

        writeVfs { VfsUtil.saveText(file, "ALPHA\nkeep\nBETA-2\n") }
        val pending = changeEnding("again.txt").hunks
        assertTrue(pending.none { it.id == alpha.id })
        assertTrue(pending.any { it.id == beta.id || it.currentText.contains("BETA") })
        assertTrue(service().progress.reviewed >= 1)
    }

    fun testBinaryFilesStayOutOfTheSession() {
        val kept = localFile("src/kept.txt", "keep")
        val binary = localFile("src/pic.png", "not-really")
        File(binary.path).writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        writeVfs { binary.refresh(false, false) }
        service().startCapture()
        writeVfs {
            VfsUtil.saveText(kept, "keep!")
            File(binary.path).writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4))
            binary.refresh(false, false)
        }
        assertEquals(listOf("kept.txt"), service().changes.map { it.path.substringAfterLast('/') })
        assertTrue(service().skipped.none { it.path.endsWith("pic.png") })
    }

    fun testBomAndCrlfArePreservedOnReject() {
        val file = localFile("src/win.txt", "placeholder\n")
        val original = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "alpha\r\nkeep\r\n".toByteArray(Charsets.UTF_8)
        File(file.path).writeBytes(original)
        writeVfs { file.refresh(false, false) }
        service().startCapture()
        val document = document(file)
        val updated = document.text.replace("alpha", "ALPHA")
        WriteCommandAction.runWriteCommandAction(project) { document.setText(updated) }
        WriteAction.run<Throwable> { FileDocumentManager.getInstance().saveDocument(document) }
        val hunk = changeEnding("win.txt").hunks.single { it.currentText.contains("ALPHA") || it.baselineText.contains("alpha") }
        val result = service().rejectHunk(file.path, hunk.id)
        assertTrue(result is ReviewResult.Applied)
        val disk = File(file.path).readBytes()
        assertEquals(0xEF.toByte(), disk[0])
        assertEquals(0xBB.toByte(), disk[1])
        assertEquals(0xBF.toByte(), disk[2])
        val text = disk.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        assertTrue(text.contains("alpha"))
        assertFalse(text.contains("ALPHA"))
        assertTrue(text.contains("\r\n"))
    }

    fun testManyFilesRecordWithinABoundedPass() {
        val anchor = localFile("src/anchor-many.txt", "anchor")
        service().startCapture()
        val started = System.nanoTime()
        writeVfs {
            repeat(200) { index ->
                val child = anchor.parent.createChildData(this, "bulk-$index.txt")
                VfsUtil.saveText(child, "line $index\n")
            }
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals(200, service().changes.count { it.kind == ChangeKind.CREATED })
        assertTrue("Recording 200 files took ${elapsedMs}ms", elapsedMs < 20_000)
    }

    fun testLargeDiffIsComputedOffTheEdtAndCoalesced() {
        service().asyncDiffMinChars = 1
        val file = localFile("src/async.txt", "base\n")
        service().startCapture()
        val document = document(file)
        WriteCommandAction.runWriteCommandAction(project) { document.setText("ONE\n") }
        WriteCommandAction.runWriteCommandAction(project) { document.setText("TWO\n") }
        val deadline = System.currentTimeMillis() + 5_000
        while (service().pendingAsyncDiffs > 0 && System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(15)
        }
        assertEquals(0, service().pendingAsyncDiffs)
        val hunks = changeEnding("async.txt").hunks
        assertTrue(hunks.isNotEmpty())
        assertTrue(hunks.any { it.currentText.contains("TWO") })
        assertTrue(hunks.none { it.currentText == "ONE\n" })
    }

    fun testScenarioCaptureTurnReviewSaveAndDelete() {
        val existing = localFile("src/tracked.txt", "alpha\nkeep\nbeta\n")
        val anchor = existing
        service().startCapture()
        writeVfs {
            VfsUtil.saveText(existing, "ALPHA\nkeep\nBETA\n")
            val created = anchor.parent.createChildData(this, "fresh.txt")
            VfsUtil.saveText(created, "fresh-body\n")
        }
        val cwd = localRoot!!.path
        val outcome = TurnCoordinator.accept(
            project,
            TurnPayload(
                cwd = cwd,
                sessionId = "thread-m5",
                turnId = "turn-m5",
                source = "codex",
                summary = "two files",
                wslDistro = null,
            ),
        )
        assertTrue(outcome is TurnOutcome.Recorded)
        val recorded = outcome as TurnOutcome.Recorded
        assertEquals(2, recorded.turn.filesChanged.size)

        val modified = changeEnding("tracked.txt")
        val created = changeEnding("fresh.txt")
        assertEquals(ChangeKind.MODIFIED, modified.kind)
        assertEquals(ChangeKind.CREATED, created.kind)
        val alpha = modified.hunks.single { it.currentText.contains("ALPHA") }
        val beta = modified.hunks.single { it.currentText.contains("BETA") }
        assertTrue(service().acceptHunk(existing.path, alpha.id) is ReviewResult.Applied)
        val rejectedHunk = service().rejectHunk(existing.path, beta.id)
        assertTrue(rejectedHunk is ReviewResult.Applied)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        val saved = File(existing.path).readText()
        val editorText = document(existing).text
        assertTrue(
            "doc='$editorText' disk='$saved' notice=${(rejectedHunk as ReviewResult.Applied).notice}",
            saved.contains("ALPHA") && saved.contains("beta") && !saved.contains("BETA"),
        )

        val rejected = service().rejectFile(created.path)
        assertTrue(rejected is ReviewResult.Applied)
        assertFalse(File(created.path).exists())
        assertTrue(File(anchor.parent.path).isDirectory)
    }

    fun testRefreshCompletionIsObservableAndIdleSkips() {
        val file = localFile("src/waited.txt", "base")
        service().startCapture()
        File(file.path).appendText("\nmore")
        val before = service().externalRefreshCount
        service().requestExternalRefresh()
        val deadline = System.currentTimeMillis() + 15_000
        while (service().externalRefreshCount == before && System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(15)
        }
        assertTrue(service().externalRefreshCount > before)
        assertTrue(service().lastExternalRefreshMillis >= 0L)
        val change = changeEnding("waited.txt")
        assertTrue((change.current as FileContent.Text).text.contains("more"))

        service().stopCapture()
        assertFalse(service().externalRefreshActive)
    }

    private fun service(): ReviewSessionService = project.service()

    private fun document(file: VirtualFile) = FileDocumentManager.getInstance().getDocument(file)!!

    private fun ensureLocalRoot(): VirtualFile {
        localRoot?.let { return it }
        val io = File(System.getProperty("java.io.tmpdir"), "acr-m5-${System.nanoTime()}")
        io.mkdirs()
        localIoRoot = io
        val root = WriteAction.compute<VirtualFile, Throwable> {
            val found = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(io)
            assertNotNull(found)
            PsiTestUtil.addContentRoot(module, found!!)
            found
        }
        localRoot = root
        return root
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
            assertNotNull(found)
            found!!
        }
    }

    private fun writeVfs(block: () -> Unit) {
        WriteAction.run<Throwable>(block)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun changeEnding(suffix: String) = service().changes.single { it.path.endsWith("/$suffix") }
}

class M5DisposalTest : BasePlatformTestCase() {
    fun testDisposeWhileCapturingDetachesListeners() {
        val service = project.service<ReviewSessionService>()
        service.notificationDelayMillis = 0
        service.externalRefreshIntervalMillis = 0
        service.startCapture()
        assertTrue(service.listening)
        assertTrue(service.externalRefreshActive)
        service.dispose()
        assertFalse(service.listening)
        assertFalse(service.externalRefreshActive)
    }
}
