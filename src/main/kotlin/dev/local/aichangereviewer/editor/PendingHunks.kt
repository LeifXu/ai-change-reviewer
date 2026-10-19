package dev.local.aichangereviewer.editor

import dev.local.aichangereviewer.session.FileChange
import dev.local.aichangereviewer.session.ReviewHunk

/**
 * One pending hunk in review order: file path, then current-document offset.
 *
 * The same order drives editor navigation and the `2/5` progress label.
 * [index] is 1-based among pending hunks only. Accepted and rejected hunks are
 * already absent from [FileChange.hunks].
 */
internal data class PendingLocation(
    val path: String,
    val hunk: ReviewHunk,
)

internal object PendingHunks {
    fun ordered(changes: List<FileChange>): List<PendingLocation> {
        return changes
            .sortedBy { it.path }
            .flatMap { change ->
                change.hunks
                    .sortedWith(compareBy({ it.startOffset2 }, { it.startOffset1 }, { it.id }))
                    .map { hunk -> PendingLocation(change.path, hunk) }
            }
    }

    fun progressText(index: Int, total: Int): String {
        if (total <= 0 || index <= 0) {
            return "0/0"
        }
        return "$index/$total"
    }

    /**
     * 1-based position of the hunk the caret is on.
     *
     * A non-empty hunk contains offsets in `[start, end)`. A deleted hunk has an
     * empty current range and contains only the offset where the baseline text
     * was removed. Between hunks, the position is the next hunk in that file.
     */
    fun currentIndex(locations: List<PendingLocation>, path: String?, offset: Int): Int {
        if (locations.isEmpty()) {
            return 0
        }
        if (path == null) {
            return 1
        }
        val inside = locations.indexOfFirst { it.path == path && contains(it.hunk, offset) }
        if (inside >= 0) {
            return inside + 1
        }
        val upcoming = locations.indexOfFirst { it.path == path && it.hunk.startOffset2 >= offset }
        if (upcoming >= 0) {
            return upcoming + 1
        }
        val lastInFile = locations.indexOfLast { it.path == path }
        if (lastInFile >= 0) {
            return lastInFile + 1
        }
        return 1
    }

    fun contains(hunk: ReviewHunk, offset: Int): Boolean {
        return if (hunk.endOffset2 > hunk.startOffset2) {
            offset >= hunk.startOffset2 && offset < hunk.endOffset2
        } else {
            offset == hunk.startOffset2
        }
    }

    /**
     * Index to land on when moving by [delta] (+1 next, -1 previous).
     *
     * From inside a hunk, this leaves that hunk. From between hunks, next lands
     * on the following one and previous lands on the one before the caret.
     * The search wraps.
     */
    fun stepIndex(locations: List<PendingLocation>, path: String?, offset: Int, delta: Int): Int {
        if (locations.isEmpty()) {
            return -1
        }
        if (path == null) {
            return if (delta >= 0) 0 else locations.lastIndex
        }
        val inside = locations.indexOfFirst { it.path == path && contains(it.hunk, offset) }
        if (inside >= 0) {
            return floorMod(inside + delta, locations.size)
        }
        if (delta >= 0) {
            val upcoming = locations.indexOfFirst { location ->
                location.path > path || (location.path == path && location.hunk.startOffset2 > offset)
            }
            return if (upcoming >= 0) upcoming else 0
        }
        val prior = locations.indexOfLast { location ->
            location.path < path || (location.path == path && location.hunk.startOffset2 < offset)
        }
        return if (prior >= 0) prior else locations.lastIndex
    }

    private fun floorMod(value: Int, size: Int): Int {
        val mod = value % size
        return if (mod < 0) mod + size else mod
    }
}
