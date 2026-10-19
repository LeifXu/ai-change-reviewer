package dev.local.aichangereviewer.toolwindow;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.ui.content.Content;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import org.jetbrains.annotations.NotNull;

/**
 * Java implementation so the class only overrides the methods it uses.
 * A Kotlin implementation also emits bridges for deprecated ToolWindowFactory defaults,
 * which the plugin verifier reports.
 */
public final class ReviewToolWindowFactory implements ToolWindowFactory, DumbAware {
    private static final Logger LOG = Logger.getInstance(ReviewToolWindowFactory.class);

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        LOG.info("Creating AI Change Reviewer tool window for '" + project.getName() + "'");
        ReviewToolWindowPanel panel = new ReviewToolWindowPanel(project);
        Content content = toolWindow.getContentManager().getFactory().createContent(panel, "", false);
        Disposer.register(content, panel);
        toolWindow.getContentManager().addContent(content);
    }

    @Override
    public boolean shouldBeAvailable(@NotNull Project project) {
        return true;
    }
}
