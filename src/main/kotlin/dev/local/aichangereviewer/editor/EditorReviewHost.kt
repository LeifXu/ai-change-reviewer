package dev.local.aichangereviewer.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.ui.EditorNotifications
import com.intellij.openapi.util.Disposer
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.CaptureStateListener
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.session.SessionListener
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Installs per-editor hunk markers and removes them with the editor or the project.
 *
 * Refresh is posted to the EDT. Capture publishes from document listeners, and
 * inlay changes are not allowed inside that write. One queued refresh wins if
 * several session events arrive before the EDT runs.
 */
@Service(Service.Level.PROJECT)
class EditorReviewHost(private val project: Project) : Disposable {
    private val refreshGeneration = AtomicInteger()
    private val notifying = AtomicBoolean()

    private val factoryListener = object : EditorFactoryListener {
        override fun editorCreated(event: EditorFactoryEvent) {
            if (event.editor.project == project) {
                refreshLater()
            }
        }

        override fun editorReleased(event: EditorFactoryEvent) {
            if (event.editor.project == project) {
                drop(event.editor)
            }
        }
    }

    private val mouseListener = object : EditorMouseListener {
        override fun mousePressed(event: EditorMouseEvent) {
            val editor = event.editor
            if (editor.project != project || editor.isDisposed) {
                return
            }
            val decorations = decorations(editor) ?: return
            val point = event.mouseEvent.point
            val located = decorations.controlUnder(point) ?: return
            decorations.notePointer(located.renderer)
            if (!located.renderer.expanded) {
                return
            }
            val control = located.renderer.controlAt(editor, located.relativeX) ?: return
            decorations.press(located.renderer, control)
            event.consume()
            located.renderer.perform(project, control)
        }
    }

    private val motionListener = object : EditorMouseMotionListener {
        override fun mouseMoved(event: EditorMouseEvent) {
            val editor = event.editor
            if (editor.project != project || editor.isDisposed) {
                return
            }
            val decorations = decorations(editor)
            if (decorations == null) {
                setHand(editor, false)
                return
            }
            val point = event.mouseEvent.point
            val logical = editor.xyToLogicalPosition(point)
            val line = logical.line.coerceIn(0, (editor.document.lineCount - 1).coerceAtLeast(0))
            val lineOffset = if (editor.document.lineCount == 0) {
                0
            } else {
                editor.document.getLineStartOffset(line)
            }
            decorations.focusAt(lineOffset)
            val located = decorations.controlUnder(point)
            decorations.notePointer(located?.renderer)
            val renderer = located?.renderer
            val control = if (renderer != null && renderer.expanded) {
                renderer.controlAt(editor, located.relativeX)
            } else {
                null
            }
            decorations.hover(renderer, control)
            setHand(editor, control != null)
            val tip = if (control != null && renderer != null) renderer.tooltip(control) else null
            if (editor.contentComponent.toolTipText != tip) {
                editor.contentComponent.toolTipText = tip
            }
        }
    }

    init {
        val factory = EditorFactory.getInstance()
        factory.addEditorFactoryListener(factoryListener, this)
        factory.eventMulticaster.addEditorMouseListener(mouseListener, this)
        factory.eventMulticaster.addEditorMouseMotionListener(motionListener, this)
        val bus = project.messageBus.connect(this)
        bus.subscribe(ReviewSessionService.SESSION_TOPIC, SessionListener { refreshLater() })
        bus.subscribe(ReviewSessionService.TOPIC, CaptureStateListener { refreshLater() })
        log.info("Editor review installed for '${project.name}'")
    }

    internal fun decorations(editor: Editor): EditorDecorations? = editor.getUserData(DECORATIONS)

    internal fun pulse(editor: Editor, hunkId: String) {
        if (editor.project != project || editor.isDisposed) {
            return
        }
        decorations(editor)?.pulse(hunkId)
    }

    private fun setHand(editor: Editor, hand: Boolean) {
        val impl = editor as? EditorImpl ?: return
        val cursor = if (hand) ReviewControlsRenderer.HAND else null
        impl.setCustomCursor(CURSOR_OWNER, cursor)
    }

    override fun dispose() {
        for (editor in EditorFactory.getInstance().editorList) {
            if (editor.project == project) {
                drop(editor)
            }
        }
    }

    private fun refreshLater() {
        if (project.isDisposed) {
            return
        }
        val generation = refreshGeneration.incrementAndGet()
        ApplicationManager.getApplication().invokeLater({
            if (generation == refreshGeneration.get() && !project.isDisposed) {
                refreshAll()
            }
        }, project.disposed)
    }

    private fun refreshAll() {
        for (editor in EditorFactory.getInstance().editorList) {
            if (editor.project == project) {
                refresh(editor)
            }
        }
    }

    private fun refresh(editor: Editor) {
        if (editor.isDisposed) {
            drop(editor)
            return
        }
        val service = project.service<ReviewSessionService>()
        val path = editorPath(editor)
        val change = if (service.state == CaptureState.CAPTURING && path != null) {
            service.changes.firstOrNull { it.path == path && it.hunks.isNotEmpty() }
        } else {
            null
        }
        if (change == null) {
            drop(editor)
            notifyBanner(editor)
            return
        }
        val decorations = decorationsFor(editor)
        decorations.apply(change)
        notifyBanner(editor)
    }

    private fun notifyBanner(editor: Editor) {
        if (!notifying.compareAndSet(false, true)) {
            return
        }
        try {
            editor.virtualFile?.let { EditorNotifications.getInstance(project).updateNotifications(it) }
        } finally {
            notifying.set(false)
        }
    }

    private fun decorationsFor(editor: Editor): EditorDecorations {
        editor.getUserData(DECORATIONS)?.let { existing ->
            if (!existing.disposed) {
                return existing
            }
        }
        val created = EditorDecorations(editor)
        Disposer.register(this, created)
        editor.putUserData(DECORATIONS, created)
        return created
    }

    private fun drop(editor: Editor) {
        val existing = editor.getUserData(DECORATIONS) ?: return
        editor.putUserData(DECORATIONS, null)
        if (!existing.disposed) {
            Disposer.dispose(existing)
        }
    }

    private fun editorPath(editor: Editor): String? {
        editor.virtualFile?.path?.let { return it }
        return FileDocumentManager.getInstance().getFile(editor.document)?.path
    }

    companion object {
        private val log = logger<EditorReviewHost>()
        private val DECORATIONS = com.intellij.openapi.util.Key.create<EditorDecorations>("ai.change.reviewer.decorations")
        private const val CURSOR_OWNER: String = "ai.change.reviewer.cursor"
    }
}
