package dev.local.aichangereviewer.session

/**
 * Whether a capture session is currently recording file changes.
 */
enum class CaptureState {
    IDLE,
    CAPTURING,
}

fun CaptureState.label(): String = when (this) {
    CaptureState.IDLE -> "Idle"
    CaptureState.CAPTURING -> "Capturing"
}
