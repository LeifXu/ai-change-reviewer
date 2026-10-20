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
    private val onAsyncUpdate: () -> Unit = {},
) {
    private val baselines = HashMap<String, FileContent>()
    private val originalPaths = HashMap<String, String>()
    private val changes = LinkedHashMap<String, FileChange>()
    private val rejected = HashSet<String>()
    private val createdText = HashMap<String, String>()
    private val userEdited = HashSet<String>()
    private val oversized = LinkedHashMap<String, String>()
    private val diffGenerations = HashMap<String, Long>()
    private val ledger = ReviewLedger()
    private val diffQueue = HunkDiffQueue { path, generation, baseline, current, hunks ->
        val publish = synchronized(lock) {
            applyComputedHunks(path, generation, baseline, current, hunks)
        }
        if (publish) {
            onAsyncUpdate()
        }
    }

    /**
     * Texts at least this many characters are diffed off the EDT.
     * Smaller texts stay on the caller thread so a review action can read hunks immediately.
     */
    @Volatile
    var asyncDiffMinChars: Int = DEFAULT_ASYNC_DIFF_CHARS

    fun clear() {
        synchronized(lock) {
            baselines.clear()
            originalPaths.clear()
            changes.clear()
            rejected.clear()
            createdText.clear()
            userEdited.clear()
            oversized.clear()
            diffGenerations.clear()
            ledger.clear()
        }
    }

    fun rememberBaseline(path: String, baseline: FileContent) {
        synchronized(lock) {
            val key = canonicalLocked(path)
            if (!isCapturing() || key in rejected || key in baselines) {
                return
            }
            baselines[key] = baseline
            originalPaths.putIfAbsent(key, key)
        }
    }

    fun applyContent(path: String, current: FileContent, now: Long): Boolean {
        synchronized(lock) {
            val key = canonicalLocked(path)
            if (!isCapturing() || key in rejected) {
                return false
            }
            return writeContentLocked(key, current, now)
        }
    }

    /**
     * Updates the stored current text even when capture is stopped.
     * Used after a reject writes the document, and before a review action so an
     * unrelated edit can shift offsets without dropping hunk ids.
     */
    fun syncContent(path: String, current: FileContent, now: Long): Boolean {
        synchronized(lock) {
            val key = canonicalLocked(path)
            if (key in rejected) {
                return false
            }
            return writeContentLocked(key, current, now)
        }
    }

    fun advanceBaseline(path: String, baseline: FileContent, now: Long) {
        synchronized(lock) {
            val key = canonicalLocked(path)
            if (key in rejected || (key !in baselines && key !in changes)) {
                return
            }
            baselines[key] = baseline
            val origin = originalPaths[key] ?: key
            val current = changes[key]?.current ?: baseline
            val first = changes[key]?.firstChangedAt ?: now
            put(key, origin, baseline, current, first, now)
        }
    }

    fun applyRename(oldPath: String, newPath: String, now: Long): Boolean {
        synchronized(lock) {
            if (!isCapturing()) {
                return false
            }
            return renameLocked(canonicalLocked(oldPath), newPath, now)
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
            val key = canonicalLocked(path)
            rejected.add(key)
            baselines.remove(key)
            originalPaths.remove(key)
            createdText.remove(key)
            userEdited.remove(key)
            ledger.forget(key)
            return changes.remove(key) != null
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
            return changes[canonicalLocked(path)]
        }
    }

    fun createdSnapshot(path: String): String? {
        synchronized(lock) {
            return createdText[canonicalLocked(path)]
        }
    }

    fun wasUserEdited(path: String): Boolean {
        synchronized(lock) {
            return canonicalLocked(path) in userEdited
        }
    }

    /**
     * A Document edit on a created file, outside a review command.
     * VFS updates from the agent do not call this, so they can still match the created bytes.
     */
    fun noteUserEdit(path: String, text: String) {
        synchronized(lock) {
            val key = canonicalLocked(path)
            val recorded = createdText[key] ?: return
            if (recorded.isEmpty() || ledger.hasToken(key) || baselines[key] !is FileContent.Absent) {
                return
            }
            val current = (changes[key]?.current as? FileContent.Text)?.text
            if (current == recorded && text != recorded) {
                userEdited.add(key)
            }
        }
    }

    fun noteOversized(path: String): Boolean {
        synchronized(lock) {
            if (!isCapturing()) {
                return false
            }
            val key = canonicalLocked(path)
            if (oversized.containsKey(key)) {
                return false
            }
            oversized[key] = SkippedFile.TOO_LARGE
            return true
        }
    }

    fun skipped(): List<SkippedFile> {
        synchronized(lock) {
            return oversized.map { (path, reason) -> SkippedFile(path, reason) }.sortedBy { it.path }
        }
    }

    fun pendingDiffs(): Int = diffQueue.pending

    fun markReviewed(path: String, ids: List<String>, status: HunkStatus) {
        synchronized(lock) {
            val key = canonicalLocked(path)
            for (id in ids) {
                ledger.force(key, id, status)
            }
            refreshReviewedCount(key)
        }
    }

    fun findHunk(path: String, hunkId: String): ReviewHunk? {
        synchronized(lock) {
            return changes[canonicalLocked(path)]?.hunks?.firstOrNull { it.id == hunkId }
        }
    }

    fun hunkIds(path: String): List<String> {
        synchronized(lock) {
            return orderedHunks(changes[canonicalLocked(path)]).map { it.id }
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
        val key = synchronized(lock) { canonicalLocked(path) }
        ledger.begin(key, hunkId, status)
        try {
            return block()
        } finally {
            ledger.end()
        }
    }

    fun unmarkReviewed(path: String, hunkId: String) {
        synchronized(lock) {
            val key = canonicalLocked(path)
            ledger.unmark(key, hunkId)
            refreshReviewedCount(key)
        }
    }

    private fun writeContentLocked(path: String, current: FileContent, now: Long): Boolean {
        val key = canonicalLocked(path)
        val baseline = baselines[key] ?: return false
        rememberCreated(key, baseline, current)
        val origin = originalPaths[key] ?: key
        val previous = changes[key]
        if (same(baseline, current) && origin == key) {
            ledger.onRecomputed(key, emptySet())
            return changes.remove(key) != null
        }
        if (previous != null && previous.originalPath == origin && same(previous.current, current)) {
            if (ledger.hasToken(key)) {
                ledger.onRecomputed(key, previous.hunks.map { it.id }.toSet())
                refreshReviewedCount(key)
            }
            return false
        }
        put(key, origin, baseline, current, previous?.firstChangedAt ?: now, now)
        return true
    }

    private fun rememberCreated(path: String, baseline: FileContent, current: FileContent) {
        if (baseline !is FileContent.Absent || current !is FileContent.Text) {
            return
        }
        if (path in userEdited || ledger.hasToken(path) || ledger.count(path) > 0) {
            if (path !in createdText) {
                createdText[path] = current.text
            }
            return
        }
        val recorded = createdText[path]
        if (recorded == null || recorded.isEmpty()) {
            createdText[path] = current.text
        }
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
        createdText.remove(oldPath)?.let { createdText[newPath] = it }
        if (oldPath in userEdited) {
            userEdited.remove(oldPath)
            userEdited.add(newPath)
        }
        oversized.remove(oldPath)?.let { oversized[newPath] = it }
        diffGenerations.remove(oldPath)?.let { diffGenerations[newPath] = it }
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
        val hunks = resolveHunks(path, baseline.textOrEmpty(), current.textOrEmpty())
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

    private fun resolveHunks(path: String, baseline: String, current: String): List<ReviewHunk> {
        if (baseline == current) {
            diffGenerations.remove(path)
            return emptyList()
        }
        val size = baseline.length.toLong() + current.length.toLong()
        if (size < asyncDiffMinChars) {
            diffGenerations.remove(path)
            return HunkComputer.compute(baseline, current)
        }
        val generation = (diffGenerations[path] ?: 0L) + 1L
        diffGenerations[path] = generation
        val previous = changes[path]?.hunks ?: emptyList()
        diffQueue.submit(path, generation, baseline, current)
        return previous
    }

    private fun applyComputedHunks(
        path: String,
        generation: Long,
        baseline: String,
        current: String,
        hunks: List<ReviewHunk>,
    ): Boolean {
        if (diffGenerations[path] != generation) {
            return false
        }
        val existing = changes[path] ?: return false
        if (existing.baseline.textOrEmpty() != baseline || existing.current.textOrEmpty() != current) {
            return false
        }
        ledger.onRecomputed(path, hunks.map { it.id }.toSet())
        changes[path] = existing.copy(hunks = hunks, reviewedHunks = ledger.count(path))
        return true
    }

    private fun canonicalLocked(path: String): String {
        if (path in baselines || path in changes || path in createdText || path in oversized || path in rejected) {
            return path
        }
        val known = baselines.keys.asSequence() + changes.keys + createdText.keys + oversized.keys + rejected
        return known.firstOrNull { PathKeys.equivalent(it, path) } ?: path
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
        const val DEFAULT_ASYNC_DIFF_CHARS: Int = 200_000

        private val log = logger<ChangeModel>()
    }
}
