package dev.local.aichangereviewer.session

/**
 * Accepted and rejected hunk ids for the current capture session.
 *
 * Visible hunks are pending and are not stored here. An id is recorded only once the
 * recomputed diff no longer contains it, which is how accept (baseline advanced) and
 * reject (document reverted) complete. If that id shows up again, the entry is dropped
 * so an undo returns the hunk to pending.
 *
 * The completion token is thread-local because the document listener runs on the same
 * thread as the write that rejects a hunk.
 */
internal class ReviewLedger {
    private val completed = HashMap<String, LinkedHashMap<String, HunkStatus>>()
    private val token = ThreadLocal<Token?>()

    private data class Token(val path: String, val id: String, val status: HunkStatus)

    fun clear() {
        completed.clear()
    }

    fun begin(path: String, id: String, status: HunkStatus) {
        token.set(Token(path, id, status))
    }

    fun end() {
        token.remove()
    }

    fun hasToken(path: String): Boolean = token.get()?.path == path

    fun count(path: String): Int = completed[path]?.size ?: 0

    fun reviewedTotal(): Int = completed.values.sumOf { it.size }

    fun relocate(oldPath: String, newPath: String) {
        if (oldPath == newPath) {
            return
        }
        val moved = completed.remove(oldPath) ?: return
        val destination = completed.getOrPut(newPath) { LinkedHashMap() }
        for ((id, status) in moved) {
            destination.putIfAbsent(id, status)
        }
    }

    fun forget(path: String) {
        completed.remove(path)
    }

    fun force(path: String, id: String, status: HunkStatus) {
        completed.getOrPut(path) { LinkedHashMap() }[id] = status
    }

    fun unmark(path: String, id: String) {
        val statuses = completed[path] ?: return
        statuses.remove(id)
        if (statuses.isEmpty()) {
            completed.remove(path)
        }
    }

    fun onRecomputed(path: String, visibleIds: Set<String>) {
        val statuses = completed[path]
        if (statuses != null) {
            val iterator = statuses.keys.iterator()
            while (iterator.hasNext()) {
                if (iterator.next() in visibleIds) {
                    iterator.remove()
                }
            }
            if (statuses.isEmpty()) {
                completed.remove(path)
            }
        }
        val current = token.get()
        if (current != null && current.path == path && current.id !in visibleIds) {
            completed.getOrPut(path) { LinkedHashMap() }[current.id] = current.status
        }
    }
}
