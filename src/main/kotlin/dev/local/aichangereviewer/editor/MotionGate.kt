package dev.local.aichangereviewer.editor

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import dev.local.aichangereviewer.external.ReviewSettings

/**
 * Whether review chrome should animate in this IDE session.
 *
 * Unit tests take the instant path so existing decoration assertions stay
 * synchronous. Reduce motion is the plugin setting (default on), Registry
 * `ui.simplified`, and `ide.animation.showing.duration` at 0.
 */
internal object MotionGate {
    fun active(project: Project?): Boolean {
        val application = ApplicationManager.getApplication()
        if (application == null || application.isUnitTestMode) {
            return false
        }
        if (project == null || project.isDisposed) {
            return false
        }
        val enabled = project.service<ReviewSettings>().animationsEnabled
        val simplified = Registry.`is`("ui.simplified", false)
        val duration = Registry.intValue("ide.animation.showing.duration", Motion.ENTER_MS)
        return Motion.allows(
            animationsEnabled = enabled,
            unitTestMode = false,
            simplifiedUi = simplified,
            showingDurationMs = duration,
        )
    }

    fun smoothScroll(project: Project?): Boolean {
        if (!active(project)) {
            return false
        }
        return UISettings.getInstance().animatedScrolling
    }
}
