package dev.local.aichangereviewer.session

/**
 * Immutable view of the capture session, safe to hand to the tool window.
 */
data class SessionSnapshot(
    val state: CaptureState,
    val sessionId: String?,
    val projectName: String,
    val startedAt: Long?,
    val changes: List<FileChange>,
    val progress: ReviewProgress = ReviewProgress(0, 0),
    val skipped: List<SkippedFile> = emptyList(),
)

internal data class CaptureSession(
    val id: String,
    val projectName: String,
    val startedAt: Long,
    val stoppedAt: Long? = null,
)
