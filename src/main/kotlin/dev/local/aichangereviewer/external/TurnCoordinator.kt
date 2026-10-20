package dev.local.aichangereviewer.external

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.SystemInfo
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.FileChange
import dev.local.aichangereviewer.session.ReviewSessionService

/**
 * Applies one parsed turn to the open project whose base path or content root
 * contains [TurnPayload.cwd].
 *
 * An active capture session gets a turn record and a notification. Idle
 * projects are not given a fabricated baseline and no session is started.
 */
internal object TurnCoordinator {
    private val log = logger<TurnCoordinator>()

    fun accept(payload: TurnPayload, now: Long = System.currentTimeMillis()): TurnOutcome {
        val project = findProject(payload) ?: return TurnOutcome.NoProject
        return accept(project, payload, now)
    }

    fun accept(project: Project, payload: TurnPayload, now: Long = System.currentTimeMillis()): TurnOutcome {
        if (project.isDisposed) {
            return TurnOutcome.NoProject
        }
        val service = project.service<ReviewSessionService>()
        if (service.state != CaptureState.CAPTURING) {
            project.service<ReviewBalloons>().captureNotRunning(payload.source)
            log.info("Turn for '${project.name}' ignored because capture is idle (source=${payload.source})")
            return TurnOutcome.NoBaseline(project)
        }
        val captureId = service.sessionId ?: return TurnOutcome.NoBaseline(project)
        val logbook = project.service<AgentTurnLog>()
        val since = logbook.previousTurnTime(captureId) ?: Long.MIN_VALUE
        val changed = filesSince(service.changes, since)
        val turn = AgentTurn(
            timeMillis = now,
            source = payload.source,
            sessionId = payload.sessionId,
            turnId = payload.turnId,
            summary = payload.summary,
            filesChanged = changed.map { it.path },
            pendingHunks = changed.sumOf { it.hunks.size },
        )
        val rows = logbook.record(captureId, turn)
        project.service<ReviewBalloons>().turnFinished(turn)
        publish(project, service)
        log.info(
            "Recorded turn ${payload.turnId ?: "(none)"} from ${payload.source} on session $captureId " +
                "for '${project.name}' (${turn.filesChanged.size} file(s), ${rows.size} turn(s))",
        )
        return TurnOutcome.Recorded(project, turn)
    }

    fun findProject(payload: TurnPayload): Project? {
        val candidates = ProjectAssociation.candidatePaths(payload.cwd, payload.wslDistro)
        val caseInsensitive = isWindows()
        var best: Project? = null
        var bestLength = -1
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed || project.isDefault) {
                continue
            }
            val base = project.basePath
            val roots = contentRoots(project)
            val matched = candidates.any { cwd ->
                ProjectAssociation.matches(cwd, base, roots, caseInsensitive)
            }
            if (!matched) {
                continue
            }
            val length = (base?.length ?: 0).coerceAtLeast(roots.maxOfOrNull { it.length } ?: 0)
            if (length > bestLength) {
                best = project
                bestLength = length
            }
        }
        return best
    }

    fun filesSince(changes: List<FileChange>, sinceExclusive: Long): List<FileChange> {
        return changes.filter { it.lastChangedAt > sinceExclusive }.sortedBy { it.path }
    }

    private fun contentRoots(project: Project): List<String> {
        return try {
            ReadAction.computeBlocking<List<String>, RuntimeException> {
                if (project.isDisposed) {
                    emptyList()
                } else {
                    ProjectRootManager.getInstance(project).contentRoots.map { it.path }
                }
            }
        } catch (failure: RuntimeException) {
            log.debug("Content roots unavailable for '${project.name}'", failure)
            emptyList()
        }
    }

    private fun publish(project: Project, service: ReviewSessionService) {
        val snapshot = service.snapshot()
        val bus = project.messageBus
        val run = Runnable {
            if (!project.isDisposed) {
                bus.syncPublisher(ReviewSessionService.SESSION_TOPIC).sessionChanged(snapshot)
            }
        }
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) {
            run.run()
        } else {
            application.invokeLater(run)
        }
    }

    private fun isWindows(): Boolean = SystemInfo.isWindows
}

internal sealed class TurnOutcome {
    data class Recorded(val project: Project, val turn: AgentTurn) : TurnOutcome()
    data class NoBaseline(val project: Project) : TurnOutcome()
    data object NoProject : TurnOutcome()
}
