package dev.local.aichangereviewer.session

import com.intellij.openapi.diagnostic.logger

/**
 * Per-session file records.
 *
 * Baselines live for the whole session, including files that later match the baseline
 * again and drop out of [changes]. That keeps a revert honest: the next edit is still
 * compared with the content from capture start, not with the reverted text.
 *
 * Every mutation takes [lock] and bails out unless [isCapturing] is true, so stop
 * capture can freeze the map by flipping that flag under the same lock.
 */
internal class ChangeModel(
    private val lock: Any,
    private val isCapturing: () -> Boolean,
) {
    private val baselines = HashMap<String, FileContent>()
    private val originalPaths = HashMap<String, String>()
    private val changes = LinkedHashMap<String, FileChange>()
    private val rejected = HashSet<String>()

    fun clear() {
        synchronized(lock) {
            baselines.clear()
            originalPaths.clear()
            changes.clear()
            rejected.clear()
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
            val baseline = baselines[path] ?: return false
            val origin = originalPaths[path] ?: path
            val previous = changes[path]
            if (same(baseline, current) && origin == path) {
                return changes.remove(path) != null
            }
            if (previous != null && previous.originalPath == origin && same(previous.current, current)) {
                return false
            }
            put(path, origin, baseline, current, previous?.firstChangedAt ?: now, now)
            return true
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
            return changes.remove(path) != null
        }
    }

    fun copyChanges(): List<FileChange> {
        synchronized(lock) {
            return changes.values.sortedBy { it.path }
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
            return true
        }
        val baseline = baselines.remove(oldPath) ?: return false
        val origin = originalPaths.remove(oldPath) ?: oldPath
        baselines[newPath] = baseline
        originalPaths[newPath] = origin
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
        if (same(baseline, current) && origin == path) {
            if (changes.remove(path) != null) {
                log.debug("Dropped $path because it matches the capture baseline")
            }
            return
        }
        val kind = classify(origin, path, baseline, current)
        val previous = changes.put(
            path,
            FileChange(path, origin, baseline, current, kind, firstChangedAt, now),
        )
        if (previous == null) {
            log.info("Tracking $kind $path")
        }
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
