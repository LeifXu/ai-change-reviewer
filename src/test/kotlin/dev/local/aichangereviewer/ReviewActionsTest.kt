package dev.local.aichangereviewer

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.HyperlinkLabel
import dev.local.aichangereviewer.actions.ReviewActionIds
import dev.local.aichangereviewer.editor.EditorReviewHost
import dev.local.aichangereviewer.editor.ReviewEditorBannerProvider
import dev.local.aichangereviewer.editor.ReviewOperations
import dev.local.aichangereviewer.session.ChangeFilter
import dev.local.aichangereviewer.session.ReviewResult
import dev.local.aichangereviewer.session.ReviewSessionService
import java.awt.Component
import java.awt.Container
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.KeyStroke

class ReviewActionsTest : BasePlatformTestCase() {
    override fun setUp() {
        super.setUp()
        val service = project.service<ReviewSessionService>()
        service.notificationDelayMillis = 0
        service.externalRefreshIntervalMillis = 0
        service.maxFileBytes = ChangeFilter.DEFAULT_MAX_FILE_BYTES
        project.service<EditorReviewHost>()
    }

    override fun tearDown() {
        try {
            if (!project.isDisposed) {
                project.service<ReviewSessionService>().stopCapture()
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            }
        } finally {
            super.tearDown()
        }
    }

    fun testAllReviewActionsAreRegisteredInTheGroup() {
        val manager = ActionManager.getInstance()
        for (id in ReviewActionIds.ALL) {
            assertNotNull("Action $id is not registered", manager.getAction(id))
        }
        val group = manager.getAction(ReviewActionIds.TOOLS_MENU) as DefaultActionGroup
        assertEquals("AI Change Reviewer", group.templatePresentation.text)
        val childIds = group.getChildren(null).mapNotNull { manager.getId(it) }.toSet()
        for (id in ReviewActionIds.ALL) {
            assertTrue("Group is missing $id", childIds.contains(id))
        }
    }

    fun testDefaultShortcutsMatchTheDocumentedSet() {
        val manager = ActionManager.getInstance()
        assertTrue(hasStroke(manager.getAction(ReviewActionIds.NEXT_CHANGE), KeyEvent.VK_PAGE_DOWN, InputEvent.ALT_DOWN_MASK))
        assertTrue(hasStroke(manager.getAction(ReviewActionIds.PREVIOUS_CHANGE), KeyEvent.VK_PAGE_UP, InputEvent.ALT_DOWN_MASK))
        assertTrue(
            hasStroke(
                manager.getAction(ReviewActionIds.ACCEPT_CHANGE_AT_CARET),
                KeyEvent.VK_Y,
                InputEvent.ALT_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK,
            ),
        )
        assertTrue(
            hasStroke(
                manager.getAction(ReviewActionIds.REJECT_CHANGE_AT_CARET),
                KeyEvent.VK_N,
                InputEvent.ALT_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK,
            ),
        )
        val ctrlAltY = KeyStroke.getKeyStroke(KeyEvent.VK_Y, InputEvent.CTRL_DOWN_MASK or InputEvent.ALT_DOWN_MASK)
        val ctrlAltN = KeyStroke.getKeyStroke(KeyEvent.VK_N, InputEvent.CTRL_DOWN_MASK or InputEvent.ALT_DOWN_MASK)
        for (id in ReviewActionIds.ALL) {
            val strokes = keyboardStrokes(manager.getAction(id))
            assertFalse(strokes.any { it == ctrlAltY || it == ctrlAltN })
        }
        val unbound = ReviewActionIds.ALL.filter { it !in ReviewActionIds.DEFAULTED }
        for (id in unbound) {
            assertTrue("$id should have no default shortcut", manager.getAction(id).shortcutSet.shortcuts.isEmpty())
        }
        assertEquals(4, ReviewActionIds.DEFAULTED.size)
    }

    fun testAtCaretActionsUseTheEdtAndAreDisabledWithoutASession() {
        val accept = require(ReviewActionIds.ACCEPT_CHANGE_AT_CARET)
        val reject = require(ReviewActionIds.REJECT_CHANGE_AT_CARET)
        val diff = require(ReviewActionIds.SHOW_DIFF_AT_CARET)
        assertEquals(ActionUpdateThread.EDT, accept.actionUpdateThread)
        assertEquals(ActionUpdateThread.EDT, reject.actionUpdateThread)
        assertEquals(ActionUpdateThread.EDT, diff.actionUpdateThread)
        assertEquals(ActionUpdateThread.BGT, require(ReviewActionIds.ACCEPT_FILE).actionUpdateThread)
        assertEquals(ActionUpdateThread.BGT, require(ReviewActionIds.REJECT_FILE).actionUpdateThread)
        assertEquals(ActionUpdateThread.BGT, require(ReviewActionIds.ACCEPT_SESSION).actionUpdateThread)
        assertEquals(ActionUpdateThread.BGT, require(ReviewActionIds.REJECT_SESSION).actionUpdateThread)
        assertEquals(ActionUpdateThread.BGT, require(ReviewActionIds.OPEN_TOOL_WINDOW).actionUpdateThread)

        val file = file("src/idle.txt", "alpha\n")
        val editor = open(file)
        for (id in listOf(
            ReviewActionIds.ACCEPT_CHANGE_AT_CARET,
            ReviewActionIds.REJECT_CHANGE_AT_CARET,
            ReviewActionIds.SHOW_DIFF_AT_CARET,
            ReviewActionIds.ACCEPT_FILE,
            ReviewActionIds.REJECT_FILE,
            ReviewActionIds.ACCEPT_SESSION,
            ReviewActionIds.REJECT_SESSION,
        )) {
            val action = require(id)
            val event = event(action, editor, file)
            action.update(event)
            assertFalse("$id should be disabled when capture is idle", event.presentation.isEnabled)
        }
    }

    fun testAcceptAtCaretKeepsTheOtherHunk() {
        val file = file("src/two.txt", "alpha\nkeep\nbeta\n")
        val service = project.service<ReviewSessionService>()
        service.startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        val editor = open(file)
        val beta = service.changes.single { it.path == file.path }.hunks.single { it.currentText.contains("BETA") }
        editor.caretModel.moveToOffset(beta.startOffset2)
        assertEquals(beta.id, ReviewOperations.nearestAtCaret(project, editor)!!.second.id)

        val accept = require(ReviewActionIds.ACCEPT_CHANGE_AT_CARET)
        val event = event(accept, editor, file)
        accept.update(event)
        assertTrue(event.presentation.isEnabled)
        accept.actionPerformed(event)

        val pending = service.changes.single { it.path == file.path }.hunks
        assertTrue(pending.none { it.currentText.contains("BETA") })
        assertNotNull(pending.singleOrNull { it.currentText.contains("ALPHA") })
        assertEquals(1, service.progress.reviewed)
    }

    fun testRejectAtCaretUsesTheNearestHunkAndReportsConflict() {
        val file = file("src/near.txt", "alpha\nkeep\nbeta\n")
        val service = project.service<ReviewSessionService>()
        service.startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        val editor = open(file)
        val alpha = service.changes.single { it.path == file.path }.hunks.single { it.currentText.contains("ALPHA") }
        val between = alpha.endOffset2
        editor.caretModel.moveToOffset(between)
        assertEquals(alpha.id, ReviewOperations.nearest(service.changes.single().hunks, between)!!.id)

        val reject = require(ReviewActionIds.REJECT_CHANGE_AT_CARET)
        val event = event(reject, editor, file)
        reject.update(event)
        assertTrue(event.presentation.isEnabled)
        reject.actionPerformed(event)

        val text = editor.document.text
        assertTrue(text.contains("alpha"))
        assertFalse(text.contains("ALPHA"))
        assertTrue(text.contains("BETA"))
        val pending = service.changes.single { it.path == file.path }.hunks
        assertEquals(1, pending.size)
        assertTrue(pending.single().currentText.contains("BETA"))

        val beta = pending.single()
        editor.caretModel.moveToOffset(beta.startOffset2)
        editor.document.setReadOnly(true)
        try {
            val blocked = event(reject, editor, file)
            reject.update(blocked)
            assertTrue(blocked.presentation.isEnabled)
            val before = editor.document.text
            reject.actionPerformed(blocked)
            assertEquals(before, editor.document.text)
            val result = ReviewOperations.rejectAtCaret(project, editor)
            assertTrue(result is ReviewResult.Conflict)
            assertEquals(0, result!!.applied)
            assertTrue((result as ReviewResult.Conflict).message.contains("near.txt"))
            assertEquals(before, editor.document.text)
            assertEquals(1, service.changes.single { it.path == file.path }.hunks.size)
        } finally {
            editor.document.setReadOnly(false)
        }
    }

    fun testSharedRejectPathReportsRegionConflict() {
        val file = file("src/region.txt", "alpha\nkeep\nbeta\n")
        val service = project.service<ReviewSessionService>()
        service.startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        val alpha = service.changes.single { it.path == file.path }.hunks.single { it.currentText.contains("ALPHA") }
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) {
            document.replaceString(alpha.startOffset2, alpha.endOffset2, alpha.currentText + "X")
        }
        val afterManual = document.text

        val result = ReviewOperations.rejectHunk(project, file.path, alpha.id)

        assertTrue(result is ReviewResult.Conflict)
        assertEquals(0, result.applied)
        assertTrue((result as ReviewResult.Conflict).message.contains("region.txt"))
        assertEquals(afterManual, document.text)
    }

    fun testBannerAcceptFileUsesTheSharedOperation() {
        val file = file("src/banner-action.txt", "alpha\nkeep\nbeta\n")
        val service = project.service<ReviewSessionService>()
        service.startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        val editor = open(file)
        val selected = FileEditorManager.getInstance(project).getSelectedEditor(file)
        assertNotNull(selected)
        val banner = ReviewEditorBannerProvider.banner(project, file, selected!!)
        assertNotNull(banner)
        val link = findLink(banner!!, "Accept file")
        assertNotNull(link)
        link!!.doClick()
        assertTrue(service.changes.none { it.path == file.path && it.hunks.isNotEmpty() })
        assertTrue(editor.document.text.contains("ALPHA"))
    }

    private fun require(id: String): AnAction {
        val action = ActionManager.getInstance().getAction(id)
        assertNotNull(action)
        return action
    }

    private fun event(action: AnAction, editor: Editor?, file: VirtualFile?): AnActionEvent {
        val builder = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
        if (editor != null) {
            builder.add(CommonDataKeys.EDITOR, editor)
        }
        if (file != null) {
            builder.add(CommonDataKeys.VIRTUAL_FILE, file)
        }
        return AnActionEvent.createEvent(
            action,
            builder.build(),
            Presentation(),
            ActionPlaces.MAIN_MENU,
            ActionUiKind.NONE,
            null,
        )
    }

    private fun hasStroke(action: AnAction, keyCode: Int, modifiers: Int): Boolean {
        val expected = KeyStroke.getKeyStroke(keyCode, modifiers)
        return keyboardStrokes(action).any { it == expected }
    }

    private fun keyboardStrokes(action: AnAction): List<KeyStroke> {
        return action.shortcutSet.shortcuts.mapNotNull { shortcut ->
            (shortcut as? KeyboardShortcut)?.firstKeyStroke
        }
    }

    private fun file(path: String, text: String): VirtualFile {
        return myFixture.addFileToProject(path, text).virtualFile
    }

    private fun edit(file: VirtualFile, text: String) {
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) {
            document.setText(text)
        }
    }

    private fun open(file: VirtualFile): Editor {
        val editor = FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file, 0), true)
        assertNotNull(editor)
        return editor!!
    }

    private fun findLink(root: Component, text: String): HyperlinkLabel? {
        if (root is HyperlinkLabel && root.text == text) {
            return root
        }
        if (root is Container) {
            for (child in root.components) {
                val found = findLink(child, text)
                if (found != null) {
                    return found
                }
            }
        }
        return null
    }
}
