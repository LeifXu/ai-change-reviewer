package dev.local.aichangereviewer

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.components.service
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.local.aichangereviewer.actions.ReviewActionIds
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.toolwindow.ReviewToolWindowPanel

class ReviewSessionServiceTest : BasePlatformTestCase() {

    fun testServiceIsAvailableForProject() {
        val service = project.service<ReviewSessionService>()

        assertNotNull(service)
        assertSame(service, project.service<ReviewSessionService>())
        assertEquals(CaptureState.IDLE, service.state)
    }

    fun testStartStopTogglesCaptureState() {
        val service = project.service<ReviewSessionService>()

        service.startCapture()
        assertEquals(CaptureState.CAPTURING, service.state)

        service.startCapture()
        assertEquals(CaptureState.CAPTURING, service.state)

        service.stopCapture()
        assertEquals(CaptureState.IDLE, service.state)

        service.stopCapture()
        assertEquals(CaptureState.IDLE, service.state)
    }

    fun testActionsUpdateCaptureState() {
        val service = project.service<ReviewSessionService>()
        val start = requireAction(ReviewActionIds.START_CAPTURE)
        val stop = requireAction(ReviewActionIds.STOP_CAPTURE)

        val idleStart = eventFor(start)
        val idleStop = eventFor(stop)
        start.update(idleStart)
        stop.update(idleStop)
        assertTrue(idleStart.presentation.isEnabled)
        assertFalse(idleStop.presentation.isEnabled)

        start.actionPerformed(eventFor(start))
        assertEquals(CaptureState.CAPTURING, service.state)

        val capturingStart = eventFor(start)
        val capturingStop = eventFor(stop)
        start.update(capturingStart)
        stop.update(capturingStop)
        assertFalse(capturingStart.presentation.isEnabled)
        assertTrue(capturingStop.presentation.isEnabled)

        stop.actionPerformed(eventFor(stop))
        assertEquals(CaptureState.IDLE, service.state)

        val restoredStart = eventFor(start)
        val restoredStop = eventFor(stop)
        start.update(restoredStart)
        stop.update(restoredStop)
        assertTrue(restoredStart.presentation.isEnabled)
        assertFalse(restoredStop.presentation.isEnabled)
    }

    fun testToolWindowPanelRefreshesWhenStateChanges() {
        val panel = ReviewToolWindowPanel(project)
        disposeOnTearDown(panel)

        assertTrue(panel.projectNameText.contains(project.name))
        assertEquals("Idle", panel.captureStateText)

        project.service<ReviewSessionService>().startCapture()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals("Capturing", panel.captureStateText)

        project.service<ReviewSessionService>().stopCapture()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals("Idle", panel.captureStateText)
    }

    private fun requireAction(id: String): AnAction {
        val action = ActionManager.getInstance().getAction(id)
        assertNotNull("Action $id is not registered", action)
        return action
    }

    private fun eventFor(action: AnAction): AnActionEvent {
        val dataContext = SimpleDataContext.getProjectContext(project)
        return AnActionEvent.createEvent(
            action,
            dataContext,
            Presentation(),
            ActionPlaces.MAIN_MENU,
            ActionUiKind.NONE,
            null,
        )
    }
}
