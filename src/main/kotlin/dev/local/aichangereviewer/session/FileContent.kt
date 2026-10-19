package dev.local.aichangereviewer.session

/**
 * Snapshot of a file's text at one moment in the session.
 *
 * [Absent] means the file did not exist (baseline) or has been deleted (current).
 * Binary files are never snapshotted; [ChangeFilter] rejects them.
 */
sealed class FileContent {
    data object Absent : FileContent()
    data class Text(val text: String) : FileContent()
}

internal fun FileContent.textOrEmpty(): String = when (this) {
    is FileContent.Absent -> ""
    is FileContent.Text -> text
}
