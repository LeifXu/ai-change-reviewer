package dev.local.aichangereviewer.editor

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.project.Project
import dev.local.aichangereviewer.session.FileChange
import dev.local.aichangereviewer.session.FileContent

/**
 * Opens the platform diff window for one session file.
 *
 * The tool window and the editor "Show diff" control both come here, so there is
 * still a single diff request and no second comparison engine.
 */
internal object ReviewDiff {
    fun show(project: Project, change: FileChange) {
        val factory = DiffContentFactory.getInstance()
        val before = when (val baseline = change.baseline) {
            is FileContent.Absent -> factory.createEmpty()
            is FileContent.Text -> factory.create(project, baseline.text)
        }
        val after = when (val current = change.current) {
            is FileContent.Absent -> factory.createEmpty()
            is FileContent.Text -> factory.create(project, current.text)
        }
        val title = change.path.substringAfterLast('/')
        DiffManager.getInstance().showDiff(
            project,
            SimpleDiffRequest(title, before, after, "Baseline", "Current"),
        )
    }
}
