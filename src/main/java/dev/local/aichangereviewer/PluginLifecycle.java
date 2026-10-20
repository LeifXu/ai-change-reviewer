package dev.local.aichangereviewer;

import com.intellij.ide.plugins.DynamicPluginListener;
import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import dev.local.aichangereviewer.session.ReviewSessionService;

/**
 * Stops capture listeners before the plugin is unloaded.
 *
 * Project close already disposes the session service. Dynamic unload does not
 * always dispose project services first.
 */
public final class PluginLifecycle implements DynamicPluginListener {
    @Override
    public void beforePluginUnload(IdeaPluginDescriptor plugin, boolean isUpdate) {
        if (!"dev.local.aichangereviewer".equals(plugin.getPluginId().getIdString())) {
            return;
        }
        for (Project project : ProjectManager.getInstance().getOpenProjects()) {
            if (project.isDisposed()) {
                continue;
            }
            project.getService(ReviewSessionService.class).dispose();
        }
    }
}
