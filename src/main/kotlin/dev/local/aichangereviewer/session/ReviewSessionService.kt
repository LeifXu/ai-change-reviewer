package dev.local.aichangereviewer.session

import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic
import java.util.concurrent.atomic.AtomicReference

/**
 * Project-level capture session.
 *
 * M0 toggles [CaptureState] and publishes [TOPIC]. It does not read files or install
 * Document/VFS listeners. M1 should attach those listeners here; the baseline must include
 * pre-existing uncommitted changes, and a later completion notice must not reset that baseline.
 */
@Service(Service.Level.PROJECT)
class ReviewSessionService(private val project: Project) {

    private val log = logger<ReviewSessionService>()
    private val stateRef = AtomicReference(CaptureState.IDLE)
    private val lock = Any()

    val state: CaptureState
        get() = stateRef.get()

    fun startCapture() {
        setState(CaptureState.CAPTURING)
    }

    fun stopCapture() {
        setState(CaptureState.IDLE)
    }

    private fun setState(target: CaptureState) {
        val previous = synchronized(lock) {
            val current = stateRef.get()
            if (current == target) {
                return@synchronized null
            }
            stateRef.set(target)
            current
        }
        if (previous == null) {
            log.info("Capture state for '${project.name}' is already $target")
            return
        }
        log.info("Capture state for '${project.name}' changed from $previous to $target")
        project.messageBus.syncPublisher(TOPIC).stateChanged(target)
    }

    companion object {
        val TOPIC: Topic<CaptureStateListener> = Topic.create(
            "AI Change Reviewer capture state",
            CaptureStateListener::class.java,
        )
    }
}
