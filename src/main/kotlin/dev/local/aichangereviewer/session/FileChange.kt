package dev.local.aichangereviewer.session

/**
 * One file's current record inside a capture session.
 *
 * [path] is the location after any rename or move. [originalPath] is the location
 * at the moment the baseline was taken. A file that returns to both its original
 * path and its baseline content is removed from the session instead of stored here.
 */
data class FileChange(
    val path: String,
    val originalPath: String,
    val baseline: FileContent,
    val current: FileContent,
    val kind: ChangeKind,
    val firstChangedAt: Long,
    val lastChangedAt: Long,
    val hunks: List<ReviewHunk> = emptyList(),
    val reviewedHunks: Int = 0,
) {
    /** Added and removed line counts for hunks that are still pending. */
    fun pendingLineDelta(): Pair<Int, Int> {
        var added = 0
        var removed = 0
        for (hunk in hunks) {
            if (hunk.status != HunkStatus.PENDING) {
                continue
            }
            val plus = visualLines(hunk.currentText)
            val minus = visualLines(hunk.baselineText)
            when (hunk.kind) {
                HunkKind.ADDED -> added += plus
                HunkKind.DELETED -> removed += minus
                HunkKind.MODIFIED -> {
                    added += plus
                    removed += minus
                }
            }
        }
        return added to removed
    }

    fun pendingLineDeltaLabel(): String {
        val (added, removed) = pendingLineDelta()
        return "+$added −$removed"
    }

    fun displayLabel(basePath: String?): String {
        val currentLabel = relativize(basePath, path)
        return if (kind == ChangeKind.RENAMED) {
            val originLabel = relativize(basePath, originalPath)
            "$originLabel -> $currentLabel  $kind"
        } else {
            "$currentLabel  $kind"
        }
    }

    private fun visualLines(text: String): Int {
        if (text.isEmpty()) {
            return 0
        }
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val parts = normalized.split('\n')
        val lines = if (parts.size > 1 && parts.last().isEmpty()) parts.dropLast(1) else parts
        return lines.size
    }

    private fun relativize(basePath: String?, absolute: String): String {
        if (basePath.isNullOrEmpty()) {
            return absolute
        }
        val prefix = basePath.trimEnd('/') + "/"
        return if (absolute.startsWith(prefix)) absolute.removePrefix(prefix) else absolute
    }
}
