package dev.local.aichangereviewer.session

/**
 * Review decision for one hunk.
 *
 * Hunks still shown in the diff are [PENDING]. [ACCEPTED] and [REJECTED] are kept
 * on the session ledger so progress survives recomputation.
 */
enum class HunkStatus {
    PENDING,
    ACCEPTED,
    REJECTED,
}
