package dev.local.aichangereviewer

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.local.aichangereviewer.external.AgentTurnLog
import dev.local.aichangereviewer.external.ExternalChangeNotifier
import dev.local.aichangereviewer.external.ExternalReviewStartup
import dev.local.aichangereviewer.external.ReviewBalloons
import dev.local.aichangereviewer.external.ReviewSettings
import dev.local.aichangereviewer.external.TurnCoordinator
import dev.local.aichangereviewer.external.TurnOutcome
import dev.local.aichangereviewer.external.TurnPayload
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ChangeFilter
import dev.local.aichangereviewer.session.ReviewSessionService

class ExternalTurnTest : BasePlatformTestCase() {
    override fun setUp() {
        super.setUp()
        val service = project.service<ReviewSessionService>()
        service.notificationDelayMillis = 0
        service.externalRefreshIntervalMillis = 0
        service.maxFileBytes = ChangeFilter.DEFAULT_MAX_FILE_BYTES
        val balloons = project.service<ReviewBalloons>()
        balloons.coalesceMillis = 0
        balloons.discardPending()
        val settings = project.service<ReviewSettings>()
        settings.autoStartCapture = false
        settings.notifyExternalChanges = true
        project.service<ExternalChangeNotifier>()
    }

    override fun tearDown() {
        try {
            if (!project.isDisposed) {
                project.service<ReviewSessionService>().stopCapture()
            }
        } finally {
            super.tearDown()
        }
    }

    fun testTurnDuringCaptureRecordsTheTurnAndNotifies() {
        val file = myFixture.addFileToProject("src/main.go", "package main\n").virtualFile
        val service = project.service<ReviewSessionService>()
        service.startCapture()
        edit(file, "package main\n\nfunc main() {}\n")

        val outcome = TurnCoordinator.accept(project, samplePayload(project.basePath!!))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertTrue(outcome is TurnOutcome.Recorded)
        assertEquals(CaptureState.CAPTURING, service.state)
        val turns = project.service<AgentTurnLog>().turns(service.sessionId)
        assertEquals(1, turns.size)
        assertEquals("codex", turns.single().source)
        assertEquals("thread-1", turns.single().sessionId)
        assertEquals("turn-1", turns.single().turnId)
        assertTrue(turns.single().filesChanged.any { it.endsWith("main.go") })
        assertTrue(turns.single().pendingHunks >= 1)
        val text = project.service<ReviewBalloons>().lastText
        assertNotNull(text)
        assertTrue(text!!.contains("Codex finished"))
        assertTrue(text.contains("changed"))
    }

    fun testZeroFileTurnDoesNotSayZeroFilesChanged() {
        assertEquals("Codex finished · no new changes", ReviewBalloons.turnText("codex", 0, 0))
        assertEquals("Codex finished · 2 files changed", ReviewBalloons.turnText("codex", 2, 4))
        assertFalse(ReviewBalloons.turnText("codex", 0, 0).contains("0 file"))
    }

    fun testTurnWithoutCaptureDoesNotCreateASession() {
        val service = project.service<ReviewSessionService>()
        assertEquals(CaptureState.IDLE, service.state)
        val sessionBefore = service.sessionId
        val changesBefore = service.changes.map { it.path }
        val turnsBefore = project.service<AgentTurnLog>().turns(sessionBefore).size

        val outcome = TurnCoordinator.accept(project, samplePayload(project.basePath!!))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertTrue(outcome is TurnOutcome.NoBaseline)
        assertEquals(CaptureState.IDLE, service.state)
        assertEquals(sessionBefore, service.sessionId)
        assertEquals(turnsBefore, project.service<AgentTurnLog>().turns(service.sessionId).size)
        val text = project.service<ReviewBalloons>().lastText
        assertNotNull(text)
        assertTrue(text!!.contains("capture wasn't running"))
        assertEquals(changesBefore, service.changes.map { it.path })
    }

    fun testNotificationsCoalesceIntoOneBalloon() {
        val balloons = project.service<ReviewBalloons>()
        val before = balloons.showCount
        balloons.coalesceMillis = 60_000
        balloons.externalChanges(listOf("/tmp/app/a.txt"))
        balloons.externalChanges(listOf("/tmp/app/b.txt"))
        assertEquals(before, balloons.showCount)

        balloons.flush()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertEquals(before + 1, balloons.showCount)
        assertEquals("External changes detected: 2 files", balloons.lastText)
    }

    fun testIdeTypingDoesNotNotifyAndExternalRefreshDoes() {
        val file = myFixture.addFileToProject("src/notes.txt", "one\n").virtualFile
        val service = project.service<ReviewSessionService>()
        service.startCapture()
        val balloons = project.service<ReviewBalloons>()
        val before = balloons.showCount

        val document = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) {
            document.insertString(document.textLength, "typed\n")
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals(before, balloons.showCount)

        val event = VFileContentChangeEvent(
            VFileEvent.REFRESH_REQUESTOR,
            file,
            file.modificationStamp,
            file.modificationStamp + 1,
            true,
        )
        project.service<ExternalChangeNotifier>().after(listOf(event))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

        assertEquals(before + 1, balloons.showCount)
        assertTrue(balloons.lastText!!.startsWith("External changes detected:"))
    }

    fun testExternalNotifyCanBeTurnedOffAndAutoStartDefaultsOff() {
        val settings = project.service<ReviewSettings>()
        assertFalse(settings.autoStartCapture)
        assertTrue(settings.notifyExternalChanges)
        ExternalReviewStartup.startCaptureIfEnabled(project)
        assertEquals(CaptureState.IDLE, project.service<ReviewSessionService>().state)

        settings.autoStartCapture = true
        ExternalReviewStartup.startCaptureIfEnabled(project)
        assertEquals(CaptureState.CAPTURING, project.service<ReviewSessionService>().state)

        settings.notifyExternalChanges = false
        val file = myFixture.addFileToProject("src/quiet.txt", "quiet\n").virtualFile
        val balloons = project.service<ReviewBalloons>()
        val before = balloons.showCount
        val event = VFileContentChangeEvent(
            VFileEvent.REFRESH_REQUESTOR,
            file,
            file.modificationStamp,
            file.modificationStamp + 1,
            true,
        )
        project.service<ExternalChangeNotifier>().after(listOf(event))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals(before, balloons.showCount)
    }

    private fun samplePayload(cwd: String): TurnPayload {
        return TurnPayload(
            cwd = cwd,
            sessionId = "thread-1",
            turnId = "turn-1",
            source = "codex",
            summary = "Done.",
            wslDistro = null,
        )
    }

    private fun edit(file: VirtualFile, text: String) {
        val document = FileDocumentManager.getInstance().getDocument(file)
        assertNotNull(document)
        WriteCommandAction.runWriteCommandAction(project) {
            document!!.setText(text)
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
}
