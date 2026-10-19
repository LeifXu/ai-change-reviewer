package dev.local.aichangereviewer.session

/**
 * How one line-level fragment differs from the baseline to the current text.
 *
 * [ADDED] lines exist only in the current text. [DELETED] lines exist only in the
 * baseline. [MODIFIED] lines differ on both sides.
 */
enum class HunkKind {
    ADDED,
    DELETED,
    MODIFIED,
}
