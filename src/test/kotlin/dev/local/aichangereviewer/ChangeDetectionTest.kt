package dev.local.aichangereviewer

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ChangeKind
import dev.local.aichangereviewer.session.FileContent
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.toolwindow.ReviewToolWindowPanel
import java.io.File

class ChangeDetectionTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        service().notificationDelayMillis = 0
    }

    override fun tearDown() {
        try {
            service().stopCapture()
        } finally {
            super.tearDown()
        }
    }

    fun testBaselineKeepsPreExistingSavedAndUnsavedContent() {
        val saved = file("src/saved.txt", "already-on-disk")
        val unsaved = file("src/unsaved.txt", "disk-copy")
        val document = FileDocumentManager.getInstance().getDocument(unsaved)!!
        WriteCommandAction.runWriteCommandAction(project) {
            document.setText("unsaved-before-capture")
        }

        service().startCapture()

        assertTrue(service().changes.isEmpty())
        assertNotNull(service().sessionId)
        assertTrue(service().listening)
        assertEquals(CaptureState.CAPTURING, service().state)

        edit(saved, "already-on-disk\nchanged")
        editDocument(document, "unsaved-before-capture\nchanged")

        val savedChange = changeEnding("saved.txt")
        val unsavedChange = changeEnding("unsaved.txt")
        assertEquals("already-on-disk", (savedChange.baseline as FileContent.Text).text)
        assertEquals("unsaved-before-capture", (unsavedChange.baseline as FileContent.Text).text)
        assertEquals(ChangeKind.MODIFIED, savedChange.kind)
        assertEquals(ChangeKind.MODIFIED, unsavedChange.kind)
    }

    fun testDocumentEditIsDetected() {
        val file = file("src/edited.txt", "base")

        service().startCapture()
        edit(file, "base-edited")

        val change = service().changes.single()
        assertTrue(change.path.endsWith("edited.txt"))
        assertEquals(ChangeKind.MODIFIED, change.kind)
        assertEquals("base", (change.baseline as FileContent.Text).text)
        assertEquals("base-edited", (change.current as FileContent.Text).text)
        assertTrue(change.lastChangedAt >= change.firstChangedAt)
    }

    fun testExternalWriteAndRefreshIsDetected() {
        val file = file("src/external.txt", "disk-base")

        service().startCapture()
        File(file.path).appendText("\nfrom-outside")
        WriteAction.run<Throwable> {
            file.refresh(false, false)
        }

        val change = service().changes.single()
        assertEquals(ChangeKind.MODIFIED, change.kind)
        assertEquals("disk-base", (change.baseline as FileContent.Text).text)
        assertTrue((change.current as FileContent.Text).text.contains("from-outside"))
    }

    fun testCreateDeleteAndRename() {
        val anchor = file("src/anchor.txt", "anchor")
        val renamedSource = file("src/old-name.txt", "same-body")
        val doomed = file("src/doomed.txt", "gone-body")
        service().startCapture()

        WriteAction.run<Throwable> {
            val created = anchor.parent.createChildData(this, "created.txt")
            VfsUtil.saveText(created, "created-body")
        }
        val createdChange = changeEnding("created.txt")
        assertTrue(createdChange.baseline is FileContent.Absent)
        assertEquals("created-body", (createdChange.current as FileContent.Text).text)
        assertEquals(ChangeKind.CREATED, createdChange.kind)

        WriteAction.run<Throwable> {
            renamedSource.rename(this, "new-name.txt")
        }
        val renamed = changeEnding("new-name.txt")
        assertEquals(ChangeKind.RENAMED, renamed.kind)
        assertTrue(renamed.originalPath.endsWith("/old-name.txt"))
        assertEquals("same-body", (renamed.baseline as FileContent.Text).text)
        assertEquals("same-body", (renamed.current as FileContent.Text).text)

        WriteAction.run<Throwable> {
            doomed.delete(this)
        }
        val deleted = service().changes.single { it.originalPath.endsWith("/doomed.txt") }
        assertEquals(ChangeKind.DELETED, deleted.kind)
        assertTrue(deleted.current is FileContent.Absent)
        assertEquals("gone-body", (deleted.baseline as FileContent.Text).text)
    }

    fun testMoveIsTrackedAsRename() {
        val source = file("src/movable.txt", "move-body")
        val destination = file("nested/placeholder.txt", "keep").parent

        service().startCapture()
        WriteAction.run<Throwable> {
            source.move(this, destination)
        }

        val change = service().changes.single()
        assertEquals(ChangeKind.RENAMED, change.kind)
        assertTrue(change.originalPath.endsWith("/src/movable.txt"))
        assertTrue(change.path.endsWith("/nested/movable.txt"))
        assertEquals("move-body", (change.current as FileContent.Text).text)
    }

    fun testExcludedPathsAndFilesOutsideTheProjectAreIgnored() {
        val kept = file("src/kept.txt", "keep")
        val ignored = listOf(".git", ".idea", "build", "out", ".gradle", "node_modules", "vendor").map { dir ->
            file("$dir/skip.txt", "secret")
        }
        val outside = File(System.getProperty("java.io.tmpdir"), "acr-m1-${System.nanoTime()}.txt")
        outside.writeText("outside")
        val outsideFile = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(outside)
        assertNotNull(outsideFile)

        try {
            service().startCapture()
            edit(kept, "keep-changed")
            ignored.forEach { target ->
                WriteAction.run<Throwable> {
                    VfsUtil.saveText(target, "secret-changed")
                }
            }
            outside.appendText("\nmore")
            WriteAction.run<Throwable> {
                outsideFile!!.refresh(false, false)
            }

            assertEquals(listOf("kept.txt"), service().changes.map { it.path.substringAfterLast('/') })
        } finally {
            outside.delete()
        }
    }

    fun testRevertToBaselineRemovesTheFile() {
        val file = file("src/revert.txt", "base")

        service().startCapture()
        edit(file, "base-x")
        assertEquals(1, service().changes.size)

        edit(file, "base")

        assertTrue(service().changes.isEmpty())
        assertEquals(CaptureState.CAPTURING, service().state)
    }

    fun testBurstOfWritesCollapsesToOneRecord() {
        val file = file("src/burst.txt", "B")
        val document = FileDocumentManager.getInstance().getDocument(file)!!

        service().startCapture()
        WriteCommandAction.runWriteCommandAction(project) {
            repeat(30) {
                document.insertString(document.textLength, "x")
            }
        }

        val change = service().changes.single()
        assertEquals("B", (change.baseline as FileContent.Text).text)
        assertEquals("B" + "x".repeat(30), (change.current as FileContent.Text).text)
        assertEquals(ChangeKind.MODIFIED, change.kind)
    }

    fun testLargeFilesAreNotSnapshotted() {
        service().maxFileBytes = 8
        val huge = file("src/huge.txt", "1234567890")
        val small = file("src/small.txt", "ok")

        service().startCapture()
        edit(huge, "1234567890!")
        edit(small, "ok!")

        assertEquals(listOf("small.txt"), service().changes.map { it.path.substringAfterLast('/') })
    }

    fun testStopDetachesListenersAndFreezesTheSession() {
        val file = file("src/frozen.txt", "S")

        service().startCapture()
        val sessionId = service().sessionId
        assertTrue(service().listening)
        edit(file, "S1")
        val frozen = (service().changes.single().current as FileContent.Text).text

        service().stopCapture()

        assertFalse(service().listening)
        assertEquals(CaptureState.IDLE, service().state)
        assertEquals(sessionId, service().sessionId)
        edit(file, "S2")
        File(file.path).appendText("\nexternal-after-stop")
        WriteAction.run<Throwable> {
            file.refresh(false, false)
        }

        val change = service().changes.single()
        assertEquals(frozen, (change.current as FileContent.Text).text)
        assertEquals("S", (change.baseline as FileContent.Text).text)
    }

    fun testToolWindowListsChangedFiles() {
        val file = file("src/listed.txt", "L")
        val panel = ReviewToolWindowPanel(project)
        disposeOnTearDown(panel)

        assertEquals("Idle", panel.captureStateText)
        assertEquals("Session: (none)", panel.sessionText)
        assertEquals("Changes: 0", panel.changeCountText)

        service().startCapture()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals("Capturing", panel.captureStateText)
        assertTrue(panel.sessionText.contains(service().sessionId!!))

        edit(file, "L2")
        service().flushPendingNotifications()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertEquals("Changes: 1", panel.changeCountText)
        assertTrue(panel.changeRows.any { row -> row.contains("listed.txt") && row.contains("MODIFIED") })
    }

    private fun service(): ReviewSessionService = project.service()

    private fun file(path: String, text: String): VirtualFile {
        return myFixture.addFileToProject(path, text).virtualFile
    }

    private fun edit(file: VirtualFile, text: String) {
        val document = FileDocumentManager.getInstance().getDocument(file)
        assertNotNull("Expected a document for ${file.path}", document)
        editDocument(document!!, text)
    }

    private fun editDocument(document: com.intellij.openapi.editor.Document, text: String) {
        WriteCommandAction.runWriteCommandAction(project) {
            document.setText(text)
        }
    }

    private fun changeEnding(suffix: String) = service().changes.single { it.path.endsWith("/$suffix") }
}
