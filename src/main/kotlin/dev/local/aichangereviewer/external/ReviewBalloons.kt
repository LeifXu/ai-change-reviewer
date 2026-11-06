package dev.local.aichangereviewer.external

import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import dev.local.aichangereviewer.editor.PendingHunks
import dev.local.aichangereviewer.editor.ReviewOperations
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.session.SessionFiles
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * One balloon per project. Bursts inside [coalesceMillis] update that balloon
 * instead of stacking new ones.
 */
@Service(Service.Level.PROJECT)
class ReviewBalloons(private val project: Project) : Disposable {
    private val lock = Any()
    private val scheduler = AppExecutorUtil.getAppScheduledExecutorService()
    private val generation = AtomicInteger()
    private var pending: PendingNotice? = null
    private var scheduled: ScheduledFuture<*>? = null
    private var visible: Notification? = null
    private var stopped = false

    @Volatile
    var coalesceMillis: Long = DEFAULT_COALESCE_MILLIS

    var showCount: Int = 0
        private set

    var lastText: String? = null
        private set

    internal fun turnFinished(turn: AgentTurn) {
        submit(PendingNotice.Turn(turn.source, turn.filesChanged.size, turn.pendingHunks))
    }

    fun externalChanges(paths: Collection<String>) {
        if (paths.isEmpty()) {
            return
        }
        submit(PendingNotice.External(paths.toSet()))
    }

    fun captureNotRunning(source: String) {
        submit(PendingNotice.NoBaseline(source))
    }

    internal fun discardPending() {
        synchronized(lock) {
            scheduled?.cancel(false)
            scheduled = null
            pending = null
            generation.incrementAndGet()
        }
    }

    fun flush() {
        val notice = synchronized(lock) {
            scheduled?.cancel(false)
            scheduled = null
            generation.incrementAndGet()
            val current = pending
            pending = null
            current
        } ?: return
        show(notice)
    }

    override fun dispose() {
        val current = synchronized(lock) {
            stopped = true
            scheduled?.cancel(false)
            scheduled = null
            pending = null
            generation.incrementAndGet()
            val shown = visible
            visible = null
            shown
        }
        current?.expire()
    }

    private fun submit(notice: PendingNotice) {
        val delay = coalesceMillis
        val ready = synchronized(lock) {
            if (stopped || project.isDisposed) {
                return
            }
            pending = merge(pending, notice)
            if (delay <= 0L) {
                val current = pending
                pending = null
                scheduled?.cancel(false)
                scheduled = null
                generation.incrementAndGet()
                current
            } else {
                val token = generation.incrementAndGet()
                scheduled?.cancel(false)
                scheduled = scheduler.schedule({
                    if (generation.get() == token) {
                        flush()
                    }
                }, delay, TimeUnit.MILLISECONDS)
                null
            }
        }
        if (ready != null) {
            show(ready)
        }
    }

    private fun show(notice: PendingNotice) {
        val text = notice.text()
        val run = Runnable {
            if (project.isDisposed || stopped) {
                return@Runnable
            }
            lastText = text
            val groupRegistered = NotificationGroupManager.getInstance()
                .isGroupRegistered(ReviewSessionService.NOTIFICATION_GROUP)
            visible?.expire()
            if (!groupRegistered) {
                log.info(text)
                showCount += 1
                return@Runnable
            }
            val notification = NotificationGroupManager.getInstance()
                .getNotificationGroup(ReviewSessionService.NOTIFICATION_GROUP)
                .createNotification("AI Change Reviewer", text, NotificationType.INFORMATION)
            when (notice) {
                is PendingNotice.NoBaseline -> {
                    notification.addAction(NotificationAction.createSimpleExpiring("Start capture") {
                        project.service<ReviewSessionService>().startCapture()
                    })
                    notification.addAction(NotificationAction.createSimpleExpiring("Dismiss") {})
                }
                else -> {
                    notification.addAction(NotificationAction.createSimpleExpiring("Review") {
                        openReview(project)
                    })
                    notification.addAction(NotificationAction.createSimpleExpiring("Dismiss") {})
                }
            }
            visible = notification
            notification.notify(project)
            showCount += 1
        }
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) {
            run.run()
        } else {
            application.invokeLater(run)
        }
    }

    private fun merge(current: PendingNotice?, incoming: PendingNotice): PendingNotice {
        if (current == null) {
            return incoming
        }
        return when {
            current is PendingNotice.External && incoming is PendingNotice.External -> {
                PendingNotice.External(current.paths + incoming.paths)
            }
            current is PendingNotice.Turn && incoming is PendingNotice.Turn -> incoming
            current is PendingNotice.Turn && incoming is PendingNotice.External -> current
            current is PendingNotice.External && incoming is PendingNotice.Turn -> incoming
            incoming is PendingNotice.NoBaseline -> incoming
            else -> incoming
        }
    }

    private sealed class PendingNotice {
        data class Turn(val source: String, val files: Int, val hunks: Int) : PendingNotice()
        data class External(val paths: Set<String>) : PendingNotice()
        data class NoBaseline(val source: String) : PendingNotice()

        fun text(): String {
            return when (this) {
                is Turn -> turnText(source, files, hunks)
                is External -> externalText(paths.size)
                is NoBaseline -> noBaselineText(source)
            }
        }
    }

    companion object {
        const val DEFAULT_COALESCE_MILLIS: Long = 800L

        private val log = logger<ReviewBalloons>()

        fun turnText(source: String, files: Int, hunks: Int): String {
            val who = sourceLabel(source)
            if (files <= 0) {
                return "$who finished · no new changes"
            }
            return "$who finished · ${changedPhrase(files)}"
        }

        private fun changedPhrase(count: Int): String {
            return if (count == 1) "1 file changed" else "$count files changed"
        }

        fun externalText(files: Int): String {
            return "External changes detected: ${filesPhrase(files)}"
        }

        fun noBaselineText(source: String): String {
            val who = sourceLabel(source)
            return "$who: can't review precisely, capture wasn't running."
        }

        fun sourceLabel(source: String): String {
            return when (source.lowercase()) {
                "codex" -> "Codex"
                "cursor" -> "Cursor"
                else -> source.replaceFirstChar { char ->
                    if (char.isLowerCase()) char.titlecase() else char.toString()
                }
            }
        }

        private fun filesPhrase(count: Int): String {
            return if (count == 1) "1 file" else "$count files"
        }

        private fun openReview(project: Project) {
            ReviewOperations.openToolWindow(project)
            val service = project.service<ReviewSessionService>()
            val first = PendingHunks.ordered(service.changes).firstOrNull() ?: return
            val file = SessionFiles.find(first.path) ?: return
            val line = first.hunk.startLine2.coerceAtLeast(0)
            val descriptor = OpenFileDescriptor(project, file, line, 0)
            val request = FileEditorOpenRequest.fromDescriptor(descriptor).withRequestFocus(true)
            FileEditorManager.getInstance(project).requestOpenTextEditor(descriptor, request)
        }
    }
}
