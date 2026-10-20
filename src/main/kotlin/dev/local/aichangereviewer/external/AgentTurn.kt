package dev.local.aichangereviewer.external

/**
 * One recorded agent turn on a capture session.
 *
 * [filesChanged] are the session files whose content moved after the previous
 * turn (or since capture start, for the first turn). A completion signal does
 * not create this record unless a capture session is already active.
 */
internal data class AgentTurn(
    val timeMillis: Long,
    val source: String,
    val sessionId: String?,
    val turnId: String?,
    val summary: String?,
    val filesChanged: List<String>,
    val pendingHunks: Int,
)
