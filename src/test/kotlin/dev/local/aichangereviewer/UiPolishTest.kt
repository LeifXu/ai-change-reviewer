package dev.local.aichangereviewer

import com.intellij.openapi.components.service
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.local.aichangereviewer.editor.HunkControl
import dev.local.aichangereviewer.editor.MotionGate
import dev.local.aichangereviewer.editor.ReviewControlsRenderer
import dev.local.aichangereviewer.external.ReviewSettings
import dev.local.aichangereviewer.external.ReviewSettingsConfigurable
import dev.local.aichangereviewer.toolwindow.FileChangeRenderer

class UiPolishTest : BasePlatformTestCase() {
    override fun setUp() {
        super.setUp()
        project.service<ReviewSettings>().animationsEnabled = true
    }

    fun testAnimationsDefaultOnAndSurviveStateCopy() {
        assertTrue(ReviewSettings.State().animationsEnabled)
        assertFalse(MotionGate.active(project))
        val stored = ReviewSettings.State()
        stored.animationsEnabled = false
        val copy = ReviewSettings()
        copy.loadState(stored)
        assertFalse(copy.animationsEnabled)
        assertTrue(project.service<ReviewSettings>().animationsEnabled)
    }

    fun testConfigurableTogglesAnimations() {
        val settings = project.service<ReviewSettings>()
        val configurable = ReviewSettingsConfigurable(project)
        configurable.createComponent()
        configurable.reset()
        assertFalse(configurable.isModified)
        settings.animationsEnabled = false
        assertTrue(configurable.isModified)
        configurable.reset()
        assertFalse(configurable.isModified)
        settings.animationsEnabled = true
        configurable.apply()
        assertFalse(settings.animationsEnabled)
    }

    fun testControlTooltipReadsTheKeymap() {
        val renderer = ReviewControlsRenderer(path = "/tmp/a.go", hunkId = "h")
        val accept = renderer.tooltip(HunkControl.ACCEPT)
        val reject = renderer.tooltip(HunkControl.REJECT)
        val diff = renderer.tooltip(HunkControl.DIFF)
        assertTrue(accept.startsWith("Accept"))
        assertTrue(accept.contains("Alt"))
        assertTrue(reject.startsWith("Reject"))
        assertTrue(reject.contains("Alt"))
        assertEquals("Show diff", diff)
    }

    fun testFileRowParserKeepsKindAndBadge() {
        val parsed = FileChangeRenderer.parse("src/main.go  MODIFIED  2 hunks, 1 pending")
        assertEquals("src/main.go", parsed.name)
        assertEquals("MODIFIED", parsed.kind)
        assertEquals("1/2", parsed.badge)
        val single = FileChangeRenderer.parse("notes.txt  ADDED  1 hunk, 0 pending")
        assertEquals("notes.txt", single.name)
        assertEquals("0/1", single.badge)
    }
}
