package dev.local.aichangereviewer.session

/**
 * Outcome of accepting or rejecting one hunk, one file, or the whole session.
 *
 * [Conflict.applied] is how many hunks were already applied before the conflict.
 * The conflicting hunk, and every hunk after it, are left untouched.
 */
sealed class ReviewResult {
    abstract val applied: Int

    data class Applied(override val applied: Int, val notice: String? = null) : ReviewResult()

    data class Conflict(override val applied: Int, val message: String) : ReviewResult()
}
