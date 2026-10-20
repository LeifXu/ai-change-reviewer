package dev.local.aichangereviewer.external

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.ChangeFilter
import dev.local.aichangereviewer.session.ReviewSessionService

/**
 * Balloon for disk changes that arrive through a VFS refresh while capture is on.
 *
 * Document edits and saves are not refreshes, so typing in the IDE does not
 * notify. The setting [ReviewSettings.notifyExternalChanges] turns the balloon
 * off. The default is on.
 */
@Service(Service.Level.PROJECT)
class ExternalChangeNotifier(private val project: Project) : Disposable, BulkFileListener {
    private val filter = ChangeFilter(project) { project.service<ReviewSessionService>().maxFileBytes }

    init {
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(VirtualFileManager.VFS_CHANGES, this)
    }

    override fun after(events: List<VFileEvent>) {
        if (project.isDisposed) {
            return
        }
        val settings = project.service<ReviewSettings>()
        if (!settings.notifyExternalChanges) {
            return
        }
        val service = project.service<ReviewSessionService>()
        if (service.state != CaptureState.CAPTURING) {
            return
        }
        val paths = externalPaths(events) { path, file ->
            when {
                file != null && file.isValid -> filter.accepts(file)
                else -> filter.acceptsUnreadable(path)
            }
        }
        if (paths.isNotEmpty()) {
            project.service<ReviewBalloons>().externalChanges(paths)
        }
    }

    override fun dispose() = Unit

    companion object {
        fun externalPaths(
            events: List<VFileEvent>,
            accepted: (String, com.intellij.openapi.vfs.VirtualFile?) -> Boolean,
        ): List<String> {
            val paths = LinkedHashSet<String>()
            for (event in events) {
                if (!event.isFromRefresh() || event.isFromSave()) {
                    continue
                }
                val path = event.path
                if (path.isBlank() || !accepted(path, event.file)) {
                    continue
                }
                paths.add(path)
            }
            return paths.toList()
        }
    }
}
