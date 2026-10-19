package dev.local.aichangereviewer.external

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project

/**
 * Turn list for the capture sessions of one project.
 *
 * Records are keyed by the capture session id. Stopping capture does not
 * delete them. A repeated [AgentTurn.turnId] updates that row instead of
 * appending another one.
 */
@Service(Service.Level.PROJECT)
class AgentTurnLog(private val project: Project) {
    private val lock = Any()
    private val bySession = LinkedHashMap<String, MutableList<AgentTurn>>()

    internal fun record(captureSessionId: String, turn: AgentTurn): List<AgentTurn> {
        synchronized(lock) {
            val rows = bySession.getOrPut(captureSessionId) { mutableListOf() }
            val turnId = turn.turnId
            if (turnId != null) {
                val existing = rows.indexOfFirst { it.turnId == turnId }
                if (existing >= 0) {
                    rows[existing] = turn
                    return rows.toList()
                }
            }
            rows.add(turn)
            return rows.toList()
        }
    }

    internal fun turns(captureSessionId: String?): List<AgentTurn> {
        if (captureSessionId == null) {
            return emptyList()
        }
        synchronized(lock) {
            return bySession[captureSessionId]?.toList() ?: emptyList()
        }
    }

    internal fun previousTurnTime(captureSessionId: String): Long? {
        synchronized(lock) {
            return bySession[captureSessionId]?.lastOrNull()?.timeMillis
        }
    }

    @Suppress("unused")
    fun projectName(): String = project.name
}
