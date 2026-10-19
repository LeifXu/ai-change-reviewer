package dev.local.aichangereviewer.toolwindow

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory

class ReviewToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        log.info("Creating AI Change Reviewer tool window for '${project.name}'")
        val panel = ReviewToolWindowPanel(project)
        val content = toolWindow.contentManager.factory.createContent(panel, "", false)
        Disposer.register(content, panel)
        toolWindow.contentManager.addContent(content)
    }

    override fun shouldBeAvailable(project: Project): Boolean = true

    companion object {
        private val log = logger<ReviewToolWindowFactory>()
    }
}
