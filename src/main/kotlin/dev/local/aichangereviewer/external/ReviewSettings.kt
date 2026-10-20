package dev.local.aichangereviewer.external

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.project.Project
import java.awt.GridLayout
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JPanel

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
        val auto = JCheckBox("Auto-start capture when the project opens")
        val notify = JCheckBox("Notify when external changes are detected during capture")
        val animations = JCheckBox("Enable animations")
        autoBox = auto
        notifyBox = notify
        animationBox = animations
        return JPanel(GridLayout(0, 1)).apply {
            add(auto)
            add(notify)
            add(animations)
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
