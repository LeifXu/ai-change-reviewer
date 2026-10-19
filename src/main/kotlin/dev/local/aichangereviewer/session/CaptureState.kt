package dev.local.aichangereviewer.session

/**
 * Session-level capture flag.
 *
 * M0 stores only this flag. File snapshots, listeners, and diffs arrive in later milestones.
 */
enum class CaptureState {
    IDLE,
    CAPTURING,
}

fun CaptureState.label(): String = when (this) {
    CaptureState.IDLE -> "Idle"
    CaptureState.CAPTURING -> "Capturing"
}
