package dev.local.aichangereviewer.session

/**
 * A path the session saw and deliberately did not diff.
 *
 * [TOO_LARGE] is shown in the tool window. Binary files and excluded directories
 * stay out of this list; they are not review candidates.
 */
data class SkippedFile(
    val path: String,
    val reason: String,
) {
    companion object {
        const val TOO_LARGE: String = "too large to review"
    }
}
