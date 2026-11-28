package dev.local.aichangereviewer.external

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.project.Project
import java.awt.BorderLayout
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JPanel
import com.intellij.util.ui.JBUI

/**
 * Per-project switches. Stored in the project's `.idea` directory.
 * Auto-start defaults to off. The external-change balloon defaults to on.
 * Animations default to on and still follow the IDE's reduce-motion registry.
 */
@State(name = "AiChangeReviewerSettings", storages = [Storage("ai-change-reviewer.xml")])
@Service(Service.Level.PROJECT)
class ReviewSettings : PersistentStateComponent<ReviewSettings.State> {
    private var state = State()

    var autoStartCapture: Boolean
        get() = state.autoStartCapture
        set(value) {
            state.autoStartCapture = value
        }

    var notifyExternalChanges: Boolean
        get() = state.notifyExternalChanges
        set(value) {
            state.notifyExternalChanges = value
        }

    var animationsEnabled: Boolean
        get() = state.animationsEnabled
        set(value) {
            state.animationsEnabled = value
        }

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    class State {
        var autoStartCapture: Boolean = false
        var notifyExternalChanges: Boolean = true
        var animationsEnabled: Boolean = true
    }
}

class ReviewSettingsConfigurable(private val project: Project) : Configurable {
    private var autoBox: JCheckBox? = null
    private var notifyBox: JCheckBox? = null
    private var animationBox: JCheckBox? = null

    override fun getDisplayName(): String = "AI Change Reviewer"

    override fun createComponent(): JComponent {
        val auto = JCheckBox("Auto-start capture when the project opens").apply {
            alignmentX = JComponent.LEFT_ALIGNMENT
        }
        val notify = JCheckBox("Notify when external changes are detected during capture").apply {
            alignmentX = JComponent.LEFT_ALIGNMENT
        }
        val animations = JCheckBox("Enable animations").apply {
            alignmentX = JComponent.LEFT_ALIGNMENT
        }
        autoBox = auto
        notifyBox = notify
        animationBox = animations
        val stack = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(4, 0)
            add(auto)
            add(Box.createVerticalStrut(JBUI.scale(8)))
            add(notify)
            add(Box.createVerticalStrut(JBUI.scale(8)))
            add(animations)
        }
        return JPanel(BorderLayout()).apply {
            add(stack, BorderLayout.NORTH)
        }
    }

    override fun isModified(): Boolean {
        val settings = project.service<ReviewSettings>()
        return autoBox?.isSelected != settings.autoStartCapture ||
            notifyBox?.isSelected != settings.notifyExternalChanges ||
            animationBox?.isSelected != settings.animationsEnabled
    }

    override fun apply() {
        val settings = project.service<ReviewSettings>()
        autoBox?.let { settings.autoStartCapture = it.isSelected }
        notifyBox?.let { settings.notifyExternalChanges = it.isSelected }
        animationBox?.let { settings.animationsEnabled = it.isSelected }
    }

    override fun reset() {
        val settings = project.service<ReviewSettings>()
        autoBox?.isSelected = settings.autoStartCapture
        notifyBox?.isSelected = settings.notifyExternalChanges
        animationBox?.isSelected = settings.animationsEnabled
    }
}
