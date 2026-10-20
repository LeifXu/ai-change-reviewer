package dev.local.aichangereviewer.session

import com.intellij.ide.IdeEventQueue
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.messages.Topic
import java.util.UUID
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Project-level capture session.
 *
 * Start capture records the session and attaches listeners. It does not read the
 * project. Each file's baseline is filled in later, on the first change, from the
 * content that was already there — uncommitted VCS edits and unsaved Document text
 * included — so those pre-existing edits are not reported as session changes.
 * Stop capture detaches the listeners and keeps the records for a later diff.
 */
@Service(Service.Level.PROJECT)
class ReviewSessionService(private val project: Project) : Disposable {

    private val log = logger<ReviewSessionService>()
    private val stateRef = AtomicReference(CaptureState.IDLE)
    private val lock = Any()
    private val epoch = AtomicInteger()
    private val publishGeneration = AtomicInteger()
    private val scheduler = AppExecutorUtil.getAppScheduledExecutorService()
    private val model = ChangeModel(
        lock = lock,
        isCapturing = { stateRef.get() == CaptureState.CAPTURING },
        onAsyncUpdate = { schedulePublish() },
    )
    private val review = HunkActions(project, model)
    private val filter = ChangeFilter(project) { maxFileBytes }

    @Volatile
    private var activeEpoch: Int = 0

    @Volatile
    private var watcher: CaptureWatcher? = null

    @Volatile
    private var externalRefresh: ExternalChangeRefresh? = null

    @Volatile
    private var pendingPublish: ScheduledFuture<*>? = null

    private var session: CaptureSession? = null

    /**
     * Upper bound, in bytes, for files this session will snapshot.
     * Adjusted from tests; it is not written to IDE settings.
     */
    @Volatile
    var maxFileBytes: Long = ChangeFilter.DEFAULT_MAX_FILE_BYTES

    /**
     * How long to wait before telling listeners that the changed-file set moved.
     * Zero publishes immediately. The file records themselves update at once.
     */
    @Volatile
    var notificationDelayMillis: Long = DEFAULT_NOTIFICATION_DELAY_MILLIS

    /**
     * How often, while capturing, to ask the VFS to refresh project content roots.
     * Zero disables the timer. Frame activation still refreshes. Not stored in IDE settings.
     */
    @Volatile
    var externalRefreshIntervalMillis: Long = DEFAULT_EXTERNAL_REFRESH_INTERVAL_MILLIS

    var asyncDiffMinChars: Int
        get() = model.asyncDiffMinChars
        set(value) {
            model.asyncDiffMinChars = value
        }

    val externalRefreshActive: Boolean
        get() = externalRefresh?.active == true

    val externalRefreshCount: Int
        get() = externalRefresh?.completedRefreshes ?: 0

    val lastExternalRefreshMillis: Long
        get() = externalRefresh?.lastDurationMillis ?: 0L

    val skippedExternalRefreshes: Int
        get() = externalRefresh?.skippedRefreshes ?: 0

    val skipped: List<SkippedFile>
        get() = model.skipped()

    fun requestExternalRefresh() {
        externalRefresh?.refreshNow(rotate = false)
    }

    fun awaitAsyncDiffs(timeoutMillis: Long = 5_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        val application = ApplicationManager.getApplication()
        while (model.pendingDiffs() > 0 && System.currentTimeMillis() < deadline) {
            if (application.isDispatchThread) {
                IdeEventQueue.getInstance().flushQueue()
            }
            Thread.sleep(15)
        }
        return model.pendingDiffs() == 0
    }

    val state: CaptureState
        get() = stateRef.get()

    val sessionId: String?
        get() = synchronized(lock) { session?.id }

    val listening: Boolean
        get() = watcher != null

    val changes: List<FileChange>
        get() = model.copyChanges()

    val progress: ReviewProgress
        get() = model.progress()

    fun startCapture() {
        val stale = synchronized(lock) {
            if (stateRef.get() == CaptureState.CAPTURING) {
                log.info("Capture state for '${project.name}' is already ${CaptureState.CAPTURING}")
                return
            }
            val previousWatcher = watcher
            val previousRefresh = externalRefresh
            watcher = null
            externalRefresh = null
            previousWatcher to previousRefresh
        }
        stale.first?.shutdown()
        stale.second?.shutdown()

        val epochForWatcher = synchronized(lock) {
            if (stateRef.get() == CaptureState.CAPTURING) {
                log.info("Capture state for '${project.name}' is already ${CaptureState.CAPTURING}")
                return
            }
            cancelPublishLocked()
            filter.clearCache()
            model.clear()
            val nextEpoch = epoch.incrementAndGet()
            activeEpoch = nextEpoch
            session = CaptureSession(
                id = UUID.randomUUID().toString(),
                projectName = project.name,
                startedAt = System.currentTimeMillis(),
            )
            stateRef.set(CaptureState.CAPTURING)
            nextEpoch
        }
        val created = CaptureWatcher(
            project = project,
            filter = filter,
            model = model,
            maxBytes = { maxFileBytes },
            epoch = epochForWatcher,
            currentEpoch = { activeEpoch },
            onActivity = { schedulePublish() },
        )
        val installed = synchronized(lock) {
            if (stateRef.get() != CaptureState.CAPTURING || activeEpoch != epochForWatcher) {
                false
            } else {
                watcher = created
                true
            }
        }
        if (!installed) {
            created.shutdown()
            return
        }
        val refresh = ExternalChangeRefresh(
            project = project,
            intervalMillis = { externalRefreshIntervalMillis },
            isCapturing = { stateRef.get() == CaptureState.CAPTURING && activeEpoch == epochForWatcher },
        )
        val refreshInstalled = synchronized(lock) {
            if (stateRef.get() != CaptureState.CAPTURING || activeEpoch != epochForWatcher) {
                false
            } else {
                externalRefresh = refresh
                true
            }
        }
        if (!refreshInstalled) {
            refresh.shutdown()
            created.shutdown()
            synchronized(lock) {
                if (watcher === created) {
                    watcher = null
                }
            }
            return
        }
        refresh.start()
        log.info("Capture state for '${project.name}' changed from ${CaptureState.IDLE} to ${CaptureState.CAPTURING}")
        log.info("Started capture session ${sessionId.orEmpty()} for '${project.name}'")
        project.messageBus.syncPublisher(TOPIC).stateChanged(CaptureState.CAPTURING)
        schedulePublish()
    }

    fun stopCapture() {
        val previous = synchronized(lock) {
            val current = stateRef.get()
            if (current == CaptureState.IDLE) {
                return@synchronized null
            }
            activeEpoch = epoch.incrementAndGet()
            val previousWatcher = watcher
            val previousRefresh = externalRefresh
            watcher = null
            externalRefresh = null
            cancelPublishLocked()
            session = session?.copy(stoppedAt = System.currentTimeMillis())
            stateRef.set(CaptureState.IDLE)
            previousWatcher to previousRefresh
        }
        if (previous == null) {
            log.info("Capture state for '${project.name}' is already ${CaptureState.IDLE}")
            return
        }
        previous.first?.shutdown()
        previous.second?.shutdown()
        val count = changes.size
        log.info("Capture state for '${project.name}' changed from ${CaptureState.CAPTURING} to ${CaptureState.IDLE}")
        log.info("Stopped capture session ${sessionId.orEmpty()} for '${project.name}' with $count file(s)")
        project.messageBus.syncPublisher(TOPIC).stateChanged(CaptureState.IDLE)
        publishSnapshot()
    }

    fun acceptHunk(path: String, hunkId: String): ReviewResult = finishReview(review.acceptHunk(path, hunkId))

    fun rejectHunk(path: String, hunkId: String): ReviewResult = finishReview(review.rejectHunk(path, hunkId))

    fun acceptFile(path: String): ReviewResult = finishReview(review.acceptFile(path))

    fun rejectFile(path: String): ReviewResult = finishReview(review.rejectFile(path))

    fun acceptSession(): ReviewResult = finishReview(review.acceptSession())

    fun rejectSession(): ReviewResult = finishReview(review.rejectSession())

    fun snapshot(): SessionSnapshot {
        return synchronized(lock) {
            SessionSnapshot(
                state = stateRef.get(),
                sessionId = session?.id,
                projectName = project.name,
                startedAt = session?.startedAt,
                changes = model.copyChanges(),
                progress = model.progress(),
                skipped = model.skipped(),
            )
        }
    }

    fun flushPendingNotifications() {
        synchronized(lock) {
            cancelPublishLocked()
        }
        publishSnapshot()
    }

    override fun dispose() {
        val previous = synchronized(lock) {
            activeEpoch = epoch.incrementAndGet()
            val previousWatcher = watcher
            val previousRefresh = externalRefresh
            watcher = null
            externalRefresh = null
            cancelPublishLocked()
            stateRef.set(CaptureState.IDLE)
            previousWatcher to previousRefresh
        }
        previous.first?.shutdown()
        previous.second?.shutdown()
    }

    private fun schedulePublish() {
        if (project.isDisposed) {
            return
        }
        val delay = notificationDelayMillis
        if (delay <= 0L) {
            publishSnapshot()
            return
        }
        val generation = publishGeneration.incrementAndGet()
        val future = scheduler.schedule({
            if (publishGeneration.get() == generation) {
                publishSnapshot()
            }
        }, delay, TimeUnit.MILLISECONDS)
        synchronized(lock) {
            pendingPublish?.cancel(false)
            pendingPublish = future
        }
    }

    private fun publishSnapshot() {
        if (project.isDisposed) {
            return
        }
        project.messageBus.syncPublisher(SESSION_TOPIC).sessionChanged(snapshot())
    }

    private fun finishReview(result: ReviewResult): ReviewResult {
        when (result) {
            is ReviewResult.Conflict -> notifyConflict(result.message)
            is ReviewResult.Applied -> result.notice?.let { notifyConflict(it) }
        }
        publishSnapshot()
        return result
    }

    private fun notifyConflict(message: String) {
        if (project.isDisposed) {
            return
        }
        val groups = NotificationGroupManager.getInstance()
        if (!groups.isGroupRegistered(NOTIFICATION_GROUP)) {
            log.warn(message)
            return
        }
        groups.getNotificationGroup(NOTIFICATION_GROUP)
            .createNotification("AI Change Reviewer", message, NotificationType.WARNING)
            .notify(project)
    }

    private fun cancelPublishLocked() {
        pendingPublish?.cancel(false)
        pendingPublish = null
        publishGeneration.incrementAndGet()
    }

    companion object {
        const val DEFAULT_NOTIFICATION_DELAY_MILLIS: Long = 150L
        const val DEFAULT_EXTERNAL_REFRESH_INTERVAL_MILLIS: Long = 1_000L
        const val NOTIFICATION_GROUP: String = "AI Change Reviewer"

        val TOPIC: Topic<CaptureStateListener> = Topic.create(
            "AI Change Reviewer capture state",
            CaptureStateListener::class.java,
        )

        val SESSION_TOPIC: Topic<SessionListener> = Topic.create(
            "AI Change Reviewer session",
            SessionListener::class.java,
        )
    }
}
