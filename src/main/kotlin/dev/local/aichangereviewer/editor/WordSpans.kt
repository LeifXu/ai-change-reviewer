package dev.local.aichangereviewer.editor

import com.intellij.diff.comparison.ComparisonManager
import com.intellij.diff.comparison.ComparisonPolicy
import com.intellij.openapi.progress.EmptyProgressIndicator

/**
 * Word ranges inside one modified line, using the public [ComparisonManager.compareWords].
 *
 * Offsets are into [after] for the current document and into [before] for a deleted inlay.
 * A failed or oversized comparison returns no spans so the line tint still shows the hunk.
 */
internal object WordSpans {
    private const val MAX_CHARS: Int = 4_000

    fun inAfter(before: String, after: String): List<Pair<Int, Int>> = spans(before, after, inAfter = true)

    fun inBefore(before: String, after: String): List<Pair<Int, Int>> = spans(before, after, inAfter = false)

    private fun spans(before: String, after: String, inAfter: Boolean): List<Pair<Int, Int>> {
        if (before == after || before.length > MAX_CHARS || after.length > MAX_CHARS) {
            return emptyList()
        }
        if (before.isEmpty() || after.isEmpty()) {
            return emptyList()
        }
        return try {
            val fragments = ComparisonManager.getInstance().compareWords(
                before,
                after,
                ComparisonPolicy.DEFAULT,
                EmptyProgressIndicator(),
            )
            fragments.mapNotNull { fragment ->
                val start1 = fragment.startOffset1
                val end1 = fragment.endOffset1
                val start2 = fragment.startOffset2
                val end2 = fragment.endOffset2
                val left = slice(before, start1, end1)
                val right = slice(after, start2, end2)
                if (left == right) {
                    return@mapNotNull null
                }
                if (inAfter) {
                    if (end2 <= start2) null else start2 to end2
                } else if (end1 <= start1) {
                    null
                } else {
                    start1 to end1
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun slice(text: String, start: Int, end: Int): String {
        val safeStart = start.coerceIn(0, text.length)
        val safeEnd = end.coerceIn(safeStart, text.length)
        return text.substring(safeStart, safeEnd)
    }
}
