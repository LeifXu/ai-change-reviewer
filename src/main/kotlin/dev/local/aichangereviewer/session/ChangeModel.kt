package dev.local.aichangereviewer.session

import com.intellij.openapi.diagnostic.logger

/**
 * Per-session file records.
 *
 * Baselines live for the whole session, including files that later match the baseline
 * again and drop out of [changes]. That keeps a revert honest: the next edit is still
 * compared with the content from capture start, not with the reverted text.
 *
 * Capture mutations take [lock] and bail out unless [isCapturing] is true, so stop
 * capture can freeze incoming watcher events by flipping that flag under the same lock.
 * Accept and reject do not check [isCapturing]: the records stay reviewable after stop.
 */
internal class ChangeModel(
    private val lock: Any,
    private val isCapturing: () -> Boolean,
) {
    private val baselines = HashMap<String, FileContent>()
    private val originalPaths = HashMap<String, String>()
    private val changes = LinkedHashMap<String, FileChange>()
    private val rejected = HashSet<String>()
    private val ledger = ReviewLedger()

    fun clear() {
        synchronized(lock) {
            baselines.clear()
            originalPaths.clear()
            changes.clear()
            rejected.clear()
            ledger.clear()
        }
    }

    fun rememberBaseline(path: String, baseline: FileContent) {
        synchronized(lock) {
            if (!isCapturing() || path in rejected || path in baselines) {
                return
            }
            baselines[path] = baseline
            originalPaths.putIfAbsent(path, path)
        }
    }

    fun applyContent(path: String, current: FileContent, now: Long): Boolean {
        synchronized(lock) {
            if (!isCapturing() || path in rejected) {
                return false
            }
            return writeContentLocked(path, current, now)
        }
    }

    /**
     * Updates the stored current text even when capture is stopped.
     * Used after a reject writes the document, and before a review action so an
     * unrelated edit can shift offsets without dropping hunk ids.
     */
    fun syncContent(path: String, current: FileContent, now: Long): Boolean {
        synchronized(lock) {
            if (path in rejected) {
                return false
            }
            return writeContentLocked(path, current, now)
        }
    }

    fun advanceBaseline(path: String, baseline: FileContent, now: Long) {
        synchronized(lock) {
            if (path in rejected || (path !in baselines && path !in changes)) {
                return
            }
            baselines[path] = baseline
            val origin = originalPaths[path] ?: path
            val current = changes[path]?.current ?: baseline
            val first = changes[path]?.firstChangedAt ?: now
            put(path, origin, baseline, current, first, now)
        }
    }

    fun applyRename(oldPath: String, newPath: String, now: Long): Boolean {
        synchronized(lock) {
            if (!isCapturing()) {
                return false
            }
            return renameLocked(oldPath, newPath, now)
        }
    }

    fun retargetPrefix(oldPrefix: String, newPrefix: String, now: Long): Boolean {
        synchronized(lock) {
            if (!isCapturing() || oldPrefix == newPrefix) {
                return false
            }
            val keys = baselines.keys.filter { it == oldPrefix || it.startsWith("$oldPrefix/") }
            if (keys.isEmpty()) {
                return false
            }
            for (key in keys) {
                val relocated = newPrefix + key.removePrefix(oldPrefix)
                renameLocked(key, relocated, now)
            }
            return true
        }
    }

    fun reject(path: String): Boolean {
        synchronized(lock) {
            if (!isCapturing()) {
                return false
            }
            rejected.add(path)
            baselines.remove(path)
            originalPaths.remove(path)
            ledger.forget(path)
            return changes.remove(path) != null
        }
    }

    fun copyChanges(): List<FileChange> {
        synchronized(lock) {
            return changes.values.sortedBy { it.path }
        }
    }

    fun progress(): ReviewProgress {
        synchronized(lock) {
            val pending = changes.values.sumOf { it.hunks.size }
            val reviewed = ledger.reviewedTotal()
            return ReviewProgress(reviewed, reviewed + pending)
        }
    }

    fun change(path: String): FileChange? {
        synchronized(lock) {
            return changes[path]
        }
    }

    fun findHunk(path: String, hunkId: String): ReviewHunk? {
        synchronized(lock) {
            return changes[path]?.hunks?.firstOrNull { it.id == hunkId }
        }
    }

    fun hunkIds(path: String): List<String> {
        synchronized(lock) {
            return orderedHunks(changes[path]).map { it.id }
        }
    }

    fun pendingPlan(): List<Pair<String, String>> {
        synchronized(lock) {
            return changes.values.sortedBy { it.path }.flatMap { change ->
                orderedHunks(change).map { hunk -> change.path to hunk.id }
            }
        }
    }

    fun <T> withReviewToken(path: String, hunkId: String, status: HunkStatus, block: () -> T): T {
        ledger.begin(path, hunkId, status)
        try {
            return block()
        } finally {
            ledger.end()
        }
    }

    fun unmarkReviewed(path: String, hunkId: String) {
        synchronized(lock) {
            ledger.unmark(path, hunkId)
            refreshReviewedCount(path)
        }
    }

    private fun writeContentLocked(path: String, current: FileContent, now: Long): Boolean {
        val baseline = baselines[path] ?: return false
        val origin = originalPaths[path] ?: path
        val previous = changes[path]
        if (same(baseline, current) && origin == path) {
            ledger.onRecomputed(path, emptySet())
            return changes.remove(path) != null
        }
        if (previous != null && previous.originalPath == origin && same(previous.current, current)) {
            if (ledger.hasToken(path)) {
                ledger.onRecomputed(path, previous.hunks.map { it.id }.toSet())
                refreshReviewedCount(path)
            }
            return false
        }
        put(path, origin, baseline, current, previous?.firstChangedAt ?: now, now)
        return true
    }

    private fun refreshReviewedCount(path: String) {
        val current = changes[path] ?: return
        val reviewed = ledger.count(path)
        if (current.reviewedHunks != reviewed) {
            changes[path] = current.copy(reviewedHunks = reviewed)
        }
    }

    private fun renameLocked(oldPath: String, newPath: String, now: Long): Boolean {
        if (oldPath == newPath) {
            return false
        }
        if (oldPath in rejected) {
            rejected.remove(oldPath)
            rejected.add(newPath)
            changes.remove(oldPath)
            ledger.relocate(oldPath, newPath)
            return true
        }
        val baseline = baselines.remove(oldPath) ?: return false
        val origin = originalPaths.remove(oldPath) ?: oldPath
        baselines[newPath] = baseline
        originalPaths[newPath] = origin
        ledger.relocate(oldPath, newPath)
        val previous = changes.remove(oldPath)
        val current = previous?.current ?: baseline
        put(newPath, origin, baseline, current, previous?.firstChangedAt ?: now, now)
        return true
    }

    private fun put(
        path: String,
        origin: String,
        baseline: FileContent,
        current: FileContent,
        firstChangedAt: Long,
        now: Long,
    ) {
        val hunks = if (baseline.textOrEmpty() == current.textOrEmpty()) {
            emptyList()
        } else {
            HunkComputer.compute(baseline.textOrEmpty(), current.textOrEmpty())
        }
        ledger.onRecomputed(path, hunks.map { it.id }.toSet())
        if (same(baseline, current) && origin == path) {
            if (changes.remove(path) != null) {
                log.debug("Dropped $path because it matches the capture baseline")
            }
            return
        }
        val kind = classify(origin, path, baseline, current)
        val previous = changes.put(
            path,
            FileChange(
                path = path,
                originalPath = origin,
                baseline = baseline,
                current = current,
                kind = kind,
                firstChangedAt = firstChangedAt,
                lastChangedAt = now,
                hunks = hunks,
                reviewedHunks = ledger.count(path),
            ),
        )
        if (previous == null) {
            log.info("Tracking $kind $path")
        }
    }

    private fun orderedHunks(change: FileChange?): List<ReviewHunk> {
        if (change == null) {
            return emptyList()
        }
        return change.hunks.sortedWith(compareBy({ it.startOffset2 }, { it.startOffset1 }, { it.id }))
    }

    private fun classify(origin: String, path: String, baseline: FileContent, current: FileContent): ChangeKind {
        return when {
            baseline is FileContent.Absent -> ChangeKind.CREATED
            current is FileContent.Absent -> ChangeKind.DELETED
            origin != path -> ChangeKind.RENAMED
            else -> ChangeKind.MODIFIED
        }
    }

    private fun same(baseline: FileContent, current: FileContent): Boolean {
        return when {
            baseline is FileContent.Absent && current is FileContent.Absent -> true
            baseline is FileContent.Text && current is FileContent.Text -> baseline.text == current.text
            else -> false
        }
    }

    companion object {
        private val log = logger<ChangeModel>()
    }
}
