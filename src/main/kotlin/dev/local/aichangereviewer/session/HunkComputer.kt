package dev.local.aichangereviewer.session

import com.intellij.diff.comparison.ComparisonManager
import com.intellij.diff.comparison.ComparisonPolicy
import com.intellij.diff.comparison.DiffTooBigException
import com.intellij.diff.fragments.LineFragment
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import java.security.MessageDigest

/**
 * Splits baseline text and current text into reviewable hunks.
 *
 * [ComparisonManager.compareLines] is the public line-fragment API used by the IDE diff
 * viewer (`com.intellij.diff.comparison`). [ComparisonPolicy.DEFAULT] keeps whitespace.
 * Inputs are normalized to `\n` with no byte-order mark first, so a Windows CRLF or BOM
 * difference is not a hunk. Word and character fragments are a lower level than a hunk,
 * and the internal ByLine comparators are not a stable API.
 *
 * A fragment's id is a truncated SHA-256 of its kind and the exact before/after slices,
 * plus an occurrence index among identical slices in document order. An edit that does not
 * touch those slices keeps the id, so an accept or reject recorded earlier still matches.
 * Two identical slices share a signature and are numbered in order; removing an earlier
 * copy renumbers the later one.
 */
internal object HunkComputer {
    fun compute(baseline: String, current: String): List<ReviewHunk> {
        val before = ReviewText.normalize(baseline)
        val after = ReviewText.normalize(current)
        if (before == after) {
            return emptyList()
        }
        val fragments = try {
            ComparisonManager.getInstance().compareLines(
                before,
                after,
                ComparisonPolicy.DEFAULT,
                EmptyProgressIndicator(),
            )
        } catch (cancelled: ProcessCanceledException) {
            throw cancelled
        } catch (_: DiffTooBigException) {
            return listOf(wholeFile(before, after))
        }
        if (fragments.isEmpty()) {
            return listOf(wholeFile(before, after))
        }
        val occurrences = HashMap<String, Int>()
        val hunks = ArrayList<ReviewHunk>(fragments.size)
        for (fragment in fragments) {
            val hunk = fromFragment(before, after, fragment, occurrences) ?: continue
            hunks.add(hunk)
        }
        if (hunks.isEmpty()) {
            return listOf(wholeFile(before, after))
        }
        return hunks
    }

    private fun fromFragment(
        baseline: String,
        current: String,
        fragment: LineFragment,
        occurrences: MutableMap<String, Int>,
    ): ReviewHunk? {
        if (!rangeIn(baseline, fragment.startOffset1, fragment.endOffset1) ||
            !rangeIn(current, fragment.startOffset2, fragment.endOffset2)
        ) {
            return null
        }
        val beforeSlice = baseline.substring(fragment.startOffset1, fragment.endOffset1)
        val afterSlice = current.substring(fragment.startOffset2, fragment.endOffset2)
        if (beforeSlice == afterSlice) {
            return null
        }
        val kind = kindOf(fragment.startLine1, fragment.endLine1, fragment.startLine2, fragment.endLine2)
        return hunk(
            kind = kind,
            startLine1 = fragment.startLine1,
            endLine1 = fragment.endLine1,
            startLine2 = fragment.startLine2,
            endLine2 = fragment.endLine2,
            startOffset1 = fragment.startOffset1,
            endOffset1 = fragment.endOffset1,
            startOffset2 = fragment.startOffset2,
            endOffset2 = fragment.endOffset2,
            beforeSlice = beforeSlice,
            afterSlice = afterSlice,
            occurrences = occurrences,
        )
    }

    private fun wholeFile(baseline: String, current: String): ReviewHunk {
        val kind = when {
            baseline.isEmpty() -> HunkKind.ADDED
            current.isEmpty() -> HunkKind.DELETED
            else -> HunkKind.MODIFIED
        }
        return hunk(
            kind = kind,
            startLine1 = 0,
            endLine1 = exclusiveLineEnd(baseline),
            startLine2 = 0,
            endLine2 = exclusiveLineEnd(current),
            startOffset1 = 0,
            endOffset1 = baseline.length,
            startOffset2 = 0,
            endOffset2 = current.length,
            beforeSlice = baseline,
            afterSlice = current,
            occurrences = HashMap(),
        )
    }

    private fun hunk(
        kind: HunkKind,
        startLine1: Int,
        endLine1: Int,
        startLine2: Int,
        endLine2: Int,
        startOffset1: Int,
        endOffset1: Int,
        startOffset2: Int,
        endOffset2: Int,
        beforeSlice: String,
        afterSlice: String,
        occurrences: MutableMap<String, Int>,
    ): ReviewHunk {
        val signature = signature(kind, beforeSlice, afterSlice)
        val occurrence = (occurrences[signature] ?: 0) + 1
        occurrences[signature] = occurrence
        return ReviewHunk(
            id = "$signature#$occurrence",
            kind = kind,
            startLine1 = startLine1,
            endLine1 = endLine1,
            startLine2 = startLine2,
            endLine2 = endLine2,
            startOffset1 = startOffset1,
            endOffset1 = endOffset1,
            startOffset2 = startOffset2,
            endOffset2 = endOffset2,
            baselineText = beforeSlice,
            currentText = afterSlice,
        )
    }

    private fun kindOf(start1: Int, end1: Int, start2: Int, end2: Int): HunkKind {
        return when {
            start1 == end1 -> HunkKind.ADDED
            start2 == end2 -> HunkKind.DELETED
            else -> HunkKind.MODIFIED
        }
    }

    private fun signature(kind: HunkKind, before: String, after: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(kind.name.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        digest.update(before.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        digest.update(after.toByteArray(Charsets.UTF_8))
        return digest.digest().take(8).joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun rangeIn(text: String, start: Int, end: Int): Boolean {
        return start in 0..text.length && end in start..text.length
    }

    private fun exclusiveLineEnd(text: String): Int {
        if (text.isEmpty()) {
            return 0
        }
        var lines = 1
        for (ch in text) {
            if (ch == '\n') {
                lines++
            }
        }
        if (text.endsWith('\n')) {
            lines--
        }
        return lines
    }
}
