package dev.local.aichangereviewer.session

/**
 * Session review progress. [reviewed] counts accepted and rejected hunks.
 * [total] is [reviewed] plus hunks that are still pending.
 */
data class ReviewProgress(
    val reviewed: Int,
    val total: Int,
) {
    val pending: Int
        get() = (total - reviewed).coerceAtLeast(0)

    fun label(): String = "Reviewed: $reviewed/$total"
}
