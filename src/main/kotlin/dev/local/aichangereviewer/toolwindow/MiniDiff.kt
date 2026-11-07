package dev.local.aichangereviewer.toolwindow

import dev.local.aichangereviewer.session.HunkKind

/**
 * Short before/after preview for a hunk card.
 *
 * A modified hunk always keeps at least one removed line and one added line.
 * Extra lines collapse into a single "… n more" row so the card stays short.
 */
internal object MiniDiff {
    const val MAX_LINES: Int = 3

    fun format(kind: HunkKind, baseline: String, current: String): String {
        val removed = lines(baseline).map { tagged("-", it) }
        val added = lines(current).map { tagged("+", it) }
        val both = kind == HunkKind.MODIFIED && removed.isNotEmpty() && added.isNotEmpty()
        if (!both) {
            val side = if (added.isNotEmpty()) added else removed
            return cap(side)
        }
        val total = removed.size + added.size
        val budget = if (total > MAX_LINES) MAX_LINES - 1 else total
        var addedTake = minOf(added.size, maxOf(1, budget - 1))
        var removedTake = minOf(removed.size, budget - addedTake)
        if (removedTake < 1) {
            removedTake = 1
            addedTake = minOf(added.size, budget - 1).coerceAtLeast(1)
        }
        val shown = removed.take(removedTake) + added.take(addedTake)
        val hidden = total - shown.size
        val rows = if (hidden > 0) shown + "… $hidden more" else shown
        return rows.joinToString("\n")
    }

    private fun cap(rows: List<String>): String {
        if (rows.size <= MAX_LINES) {
            return rows.joinToString("\n")
        }
        val shown = rows.take(MAX_LINES - 1)
        val hidden = rows.size - shown.size
        return (shown + "… $hidden more").joinToString("\n")
    }

    private fun tagged(prefix: String, line: String): String {
        val body = if (line.isEmpty()) "(blank line)" else line
        return "$prefix $body"
    }

    private fun lines(text: String): List<String> {
        if (text.isEmpty()) {
            return emptyList()
        }
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val parts = normalized.split('\n')
        val body = if (parts.size > 1 && parts.last().isEmpty()) parts.dropLast(1) else parts
        return body
    }
}
