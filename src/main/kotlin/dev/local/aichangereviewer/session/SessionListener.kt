package dev.local.aichangereviewer.session

fun interface SessionListener {
    fun sessionChanged(snapshot: SessionSnapshot)
}
