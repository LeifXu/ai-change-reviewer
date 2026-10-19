package dev.local.aichangereviewer.session

/**
 * What the session currently believes about a file, relative to its baseline.
 *
 * A rename or move keeps [RENAMED] even when the bytes also differ; both the baseline
 * text and the current text are still stored for a later diff.
 */
enum class ChangeKind {
    CREATED,
    MODIFIED,
    DELETED,
    RENAMED,
}
