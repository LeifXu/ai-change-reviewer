package dev.local.aichangereviewer.session

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.openapi.wm.IdeFrame
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pulls external disk writes into the VFS while a capture session is running.
 *
 * IntelliJ's native watcher can see the write, but 2026.2 applies those dirty
 * paths on frame activation or on a background interval of about 15 seconds.
 * A focused IDE therefore misses a shell append for several seconds. This type
 * watches the content roots for the session and asks the VFS to refresh those
 * roots asynchronously. It does not read file contents itself.
 *
 * Windows and WSL paths such as `\\wsl$` are often reported unwatchable by
 * fsnotifier. The periodic refresh does not depend on that watcher. That
 * combination has not been tested on Windows or WSL.
 */
internal class ExternalChangeRefresh(
    private val project: Project,
    private val intervalMillis: () -> Long,
    private val isCapturing: () -> Boolean,
) {
    private val disposable: Disposable = Disposer.newDisposable("AI Change Reviewer external refresh")
    private val scheduler = AppExecutorUtil.getAppScheduledExecutorService()
    private val refreshInFlight = AtomicBoolean(false)
    private var watchRequests: Set<LocalFileSystem.WatchRequest> = emptySet()
    private var watchedPaths: Set<String> = emptySet()
    private var task: ScheduledFuture<*>? = null
    private var stopped = false

    val active: Boolean
        get() = !stopped

    fun start() {
        if (stopped || project.isDisposed) {
            return
        }
        ensureWatched(contentRoots())
        ApplicationManager.getApplication().messageBus.connect(disposable)
            .subscribe(
                ApplicationActivationListener.TOPIC,
                object : ApplicationActivationListener {
                    override fun applicationActivated(ideFrame: IdeFrame) {
                        if (ideFrame.project == project) {
                            refreshNow()
                        }
                    }
                },
            )
        val delay = intervalMillis().coerceAtLeast(0L)
        if (delay > 0L) {
            task = scheduler.scheduleWithFixedDelay(
                {
                    if (!stopped && isCapturing() && !project.isDisposed) {
                        refreshNow()
                    }
                },
                delay,
                delay,
                TimeUnit.MILLISECONDS,
            )
            log.info("External refresh for '${project.name}' every ${delay}ms")
        }
    }

    fun shutdown() {
        if (stopped) {
            return
        }
        stopped = true
        task?.cancel(false)
        task = null
        refreshInFlight.set(false)
        val requests = watchRequests
        watchRequests = emptySet()
        watchedPaths = emptySet()
        if (requests.isNotEmpty()) {
            LocalFileSystem.getInstance().removeWatchedRoots(requests)
        }
        Disposer.dispose(disposable)
        log.info("External refresh for '${project.name}' stopped")
    }

    fun refreshNow() {
        if (stopped || !isCapturing() || project.isDisposed) {
            return
        }
        if (!refreshInFlight.compareAndSet(false, true)) {
            return
        }
        val roots = try {
            contentRoots()
        } catch (failure: RuntimeException) {
            refreshInFlight.set(false)
            log.debug("External refresh skipped for '${project.name}'", failure)
            return
        }
        if (roots.isEmpty()) {
            refreshInFlight.set(false)
            return
        }
        ensureWatched(roots)
        try {
            // Async and limited to content roots. Children are marked dirty so an append,
            // which does not change the directory mtime, is still re-stated.
            VfsUtil.markDirty(true, true, *roots.toTypedArray())
            RefreshQueue.getInstance().refresh(true, true, { refreshInFlight.set(false) }, roots)
        } catch (cancelled: ProcessCanceledException) {
            refreshInFlight.set(false)
            throw cancelled
        } catch (failure: RuntimeException) {
            refreshInFlight.set(false)
            log.debug("External refresh failed for '${project.name}'", failure)
        }
    }

    private fun ensureWatched(roots: List<VirtualFile>) {
        if (stopped) {
            return
        }
        val paths = roots.map { it.path }.toSet()
        if (paths == watchedPaths) {
            return
        }
        val fileSystem = LocalFileSystem.getInstance()
        val previous = watchRequests
        val registered = if (paths.isEmpty()) {
            emptySet()
        } else {
            fileSystem.addRootsToWatch(paths, true)
        }
        watchRequests = registered
        watchedPaths = paths
        if (previous.isNotEmpty()) {
            fileSystem.removeWatchedRoots(previous)
        }
    }

    private fun contentRoots(): List<VirtualFile> {
        if (project.isDisposed) {
            return emptyList()
        }
        return ReadAction.computeBlocking<List<VirtualFile>, RuntimeException> {
            if (project.isDisposed) {
                return@computeBlocking emptyList()
            }
            ProjectRootManager.getInstance(project).contentRoots.filter { root ->
                root.isValid && root.isDirectory && root.isInLocalFileSystem
            }
        }
    }

    companion object {
        private val log = logger<ExternalChangeRefresh>()
    }
}
