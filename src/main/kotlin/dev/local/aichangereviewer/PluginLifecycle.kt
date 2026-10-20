package dev.local.aichangereviewer

import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.openapi.components.service
import com.intellij.openapi.project.ProjectManager
import dev.local.aichangereviewer.session.ReviewSessionService

/**
 * Stops capture listeners before the plugin is unloaded.
 *
 * Project close already disposes [ReviewSessionService]. Dynamic unload does not
 * always dispose project services first, so this listener shuts the session down
 * while the project is still open.
 */
internal class PluginLifecycle : DynamicPluginListener {
    override fun beforePluginUnload(plugin: IdeaPluginDescriptor, isUpdate: Boolean) {
        if (plugin.pluginId.idString != PLUGIN_ID) {
            return
        }
        for (project in ProjectManager.getInstance().openProjects) {
            if (project.isDisposed) {
                continue
            }
            project.service<ReviewSessionService>().dispose()
        }
    }

    companion object {
        const val PLUGIN_ID: String = "dev.local.aichangereviewer"
    }
}
