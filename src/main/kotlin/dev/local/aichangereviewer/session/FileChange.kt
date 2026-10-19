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
    fun displayLabel(basePath: String?): String {
        val currentLabel = relativize(basePath, path)
        return if (kind == ChangeKind.RENAMED) {
            val originLabel = relativize(basePath, originalPath)
            "$originLabel -> $currentLabel  $kind"
        } else {
            "$currentLabel  $kind"
        }
    }

    private fun relativize(basePath: String?, absolute: String): String {
        if (basePath.isNullOrEmpty()) {
            return absolute
        }
        val prefix = basePath.trimEnd('/') + "/"
        return if (absolute.startsWith(prefix)) absolute.removePrefix(prefix) else absolute
    }
}
