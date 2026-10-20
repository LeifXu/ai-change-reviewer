package dev.local.aichangereviewer.external

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import dev.local.aichangereviewer.session.ReviewSessionService
import org.jetbrains.ide.BuiltInServerManager

/**
 * Starts the external-change listener when a project opens, and starts capture
 * when that project's auto-start setting is on. The default is off.
 *
 * Also publishes the loopback endpoint file once the built-in server is up.
 * Unit tests skip that wait.
 */
class ExternalReviewStartup : ProjectActivity, DumbAware {
    override suspend fun execute(project: Project) {
        project.service<ExternalChangeNotifier>()
        startCaptureIfEnabled(project)
        if (!ApplicationManager.getApplication().isUnitTestMode) {
            publishEndpoint()
        }
    }

    companion object {
        private val log = logger<ExternalReviewStartup>()
        private val publishStarted = java.util.concurrent.atomic.AtomicBoolean(false)

        fun startCaptureIfEnabled(project: Project) {
            if (project.isDisposed) {
                return
            }
            if (project.service<ReviewSettings>().autoStartCapture) {
                project.service<ReviewSessionService>().startCapture()
            }
        }

        fun publishEndpoint() {
            if (!publishStarted.compareAndSet(false, true)) {
                return
            }
            ApplicationManager.getApplication().executeOnPooledThread {
                try {
                    val port = BuiltInServerManager.getInstance().waitForStart().port
                    TurnEndpointFile.publish(port)
                } catch (failure: RuntimeException) {
                    publishStarted.set(false)
                    log.warn("Turn endpoint was not published")
                }
            }
        }
    }
}
