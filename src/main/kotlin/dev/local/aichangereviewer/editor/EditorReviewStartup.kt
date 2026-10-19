package dev.local.aichangereviewer.editor

import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity

/**
 * Loads [EditorReviewHost] when the project opens, so markers appear even if
 * the tool window has not been opened yet.
 */
class EditorReviewStartup : ProjectActivity, DumbAware {
    override suspend fun execute(project: Project) {
        project.service<EditorReviewHost>()
    }
}
