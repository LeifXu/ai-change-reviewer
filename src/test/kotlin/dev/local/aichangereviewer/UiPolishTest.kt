package dev.local.aichangereviewer

import com.intellij.openapi.components.service
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.local.aichangereviewer.editor.ClusterPlacement
import dev.local.aichangereviewer.editor.ControlBox
import dev.local.aichangereviewer.editor.ReviewColors
import java.awt.Color
import dev.local.aichangereviewer.editor.HunkControl
import dev.local.aichangereviewer.editor.MotionGate
import dev.local.aichangereviewer.editor.ReviewControlsRenderer
import dev.local.aichangereviewer.external.ReviewSettings
import dev.local.aichangereviewer.external.ReviewSettingsConfigurable
import dev.local.aichangereviewer.session.HunkComputer
import dev.local.aichangereviewer.session.HunkKind
import dev.local.aichangereviewer.toolwindow.FileChangeRenderer
import dev.local.aichangereviewer.toolwindow.MiniDiff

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

    fun testModifiedMiniDiffShowsRemovedAndAddedLines() {
        val text = MiniDiff.format(
            HunkKind.MODIFIED,
            "println(\"reviewed\")\nprintln(\"added\")\n",
            "println(\"reviewed again\")\n",
        )
        assertTrue(text.contains("- println(\"reviewed\")"))
        assertTrue(text.contains("- println(\"added\")"))
        assertTrue(text.contains("+ println(\"reviewed again\")"))
        assertFalse(text.contains("more"))
    }

    fun testSampleDeletionKeepsTheBlankLine() {
        val baseline = "package main\n\nfunc main() {\n\tprintln(\"reviewed\")\n\tprintln(\"added\")\n}\n\nfunc second() { println(\"second-hunk\") }\n\nfunc third() { println(\"third-hunk\") }\n"
        val current = "package main\n\nfunc main() {\n\tprintln(\"reviewed again\")\n}\n\nfunc third() { println(\"third-hunk\") }\n\nfunc fourth() { println(\"brand new\") }\n"
        val deleted = HunkComputer.compute(baseline, current).filter { it.kind == HunkKind.DELETED }
        assertEquals(1, deleted.size)
        val hunk = deleted.single()
        val preview = MiniDiff.format(hunk.kind, hunk.baselineText, hunk.currentText)
        assertTrue(
            "label=${hunk.lineLabel()} baseline=${hunk.baselineText.replace("\n", "\\n")} preview=$preview",
            preview.contains("(blank line)"),
        )
    }

    fun testBlankDeletedLineIsLabeled() {
        val text = MiniDiff.format(HunkKind.DELETED, "func second()\n\n", "")
        assertTrue(text.contains("- func second()"))
        assertTrue(text.contains("- (blank line)"))
        assertFalse(text.lines().any { it == "-" || it == "- " })
    }

    fun testModifiedMiniDiffCapsWithAMoreLine() {
        val before = (1..6).joinToString("\n") { "old$it" } + "\n"
        val after = (1..5).joinToString("\n") { "new$it" } + "\n"
        val lines = MiniDiff.format(HunkKind.MODIFIED, before, after).lines()
        assertTrue(lines.size <= MiniDiff.MAX_LINES)
        assertTrue(lines.any { it.startsWith("- ") })
        assertTrue(lines.any { it.startsWith("+ ") })
        assertTrue(lines.last().contains("more"))
    }

    fun testLineTintIsAnOpaqueMixOfTheEditorBackground() {
        val background = Color(25, 26, 28)
        val ink = Color(170, 222, 170)
        assertEquals(background.rgb, ReviewColors.opaqueTint(ink, background, 0f).rgb)
        assertEquals(ink.rgb, ReviewColors.opaqueTint(ink, background, 1f).rgb)
        val soft = ReviewColors.opaqueTint(ink, background, 0.22f)
        assertEquals(255, soft.alpha)
        assertTrue(soft.green < ink.green)
        assertTrue(soft.green > background.green)
    }

    fun testClusterStaysAfterTheTextAndRefusesToCoverIt() {
        assertTrue(ClusterPlacement.fits(40, 120, 400, 8))
        assertFalse(ClusterPlacement.fits(360, 120, 400, 8))
        assertFalse(ClusterPlacement.fits(0, 500, 100, 8))
        assertTrue(ClusterPlacement.fits(0, 500, 0, 8))
        assertFalse(ClusterPlacement.fits(40, 120, -1, 8))
    }

    fun testUsableRightRemovesScrollbarAndGutter() {
        assertEquals(338, ClusterPlacement.usableRight(0, 400, 14, 48))
        assertEquals(0, ClusterPlacement.usableRight(0, 0, 14, 48))
        assertEquals(200, ClusterPlacement.usableRight(20, 180, 0, 0))
    }

    fun testFullClusterDoesNotFitTheNarrowVisibleArea() {
        val right = ClusterPlacement.usableRight(0, 400, 14, 48)
        val boxes = listOf(
            ControlBox(HunkControl.ACCEPT, 4, 62),
            ControlBox(HunkControl.REJECT, 72, 62),
        )
        val width = ClusterPlacement.clusterWidth(boxes, 6)
        assertEquals(72 + 62 + 6, width)
        assertFalse(ClusterPlacement.fits(250, width, right, 8))
        assertTrue(ClusterPlacement.fits(40, width, right, 8))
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
