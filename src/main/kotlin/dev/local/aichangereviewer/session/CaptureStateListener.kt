package dev.local.aichangereviewer.session

/**
 * Notified on the publisher's thread after the capture flag actually changes.
 */
fun interface CaptureStateListener {
    fun stateChanged(state: CaptureState)
}
