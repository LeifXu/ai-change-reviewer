package dev.local.aichangereviewer.session

/**
 * One reviewable line fragment.
 *
 * Offsets are into the baseline ([startOffset1], [endOffset1]) and current
 * ([startOffset2], [endOffset2]) strings used to compute the fragment. Line numbers
 * are 0-based and the end is exclusive, matching [com.intellij.diff.fragments.LineFragment].
 *
 * [id] stays the same across recomputation when this fragment's before/after text does
 * not change, including when an unrelated edit shifts the offsets.
 */
data class ReviewHunk(
    val id: String,
    val kind: HunkKind,
    val startLine1: Int,
    val endLine1: Int,
    val startLine2: Int,
    val endLine2: Int,
    val startOffset1: Int,
    val endOffset1: Int,
    val startOffset2: Int,
    val endOffset2: Int,
    val baselineText: String,
    val currentText: String,
    val status: HunkStatus = HunkStatus.PENDING,
) {
    fun lineLabel(): String {
        val (start, end) = when (kind) {
            HunkKind.DELETED -> startLine1 to endLine1
            else -> startLine2 to endLine2
        }
        if (end <= start + 1) {
            return "line ${start + 1}"
        }
        return "lines ${start + 1}-$end"
    }

    fun preview(limit: Int = 42): String {
        val raw = when (kind) {
            HunkKind.DELETED -> baselineText
            else -> currentText.ifEmpty { baselineText }
        }
        val flat = raw.replace("\r\n", "\n").replace('\n', ' ').replace('\r', ' ').trim()
        if (flat.isEmpty()) {
            return "(empty)"
        }
        return if (flat.length <= limit) flat else flat.take(limit - 1) + "…"
    }
}
