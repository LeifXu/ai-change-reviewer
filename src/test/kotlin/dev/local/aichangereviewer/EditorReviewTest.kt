package dev.local.aichangereviewer

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.diff.DiffColors
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.markup.EffectType
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.util.function.BooleanSupplier
import dev.local.aichangereviewer.actions.ReviewActionIds
import dev.local.aichangereviewer.editor.DeletedLinesRenderer
import dev.local.aichangereviewer.editor.EditorReviewHost
import dev.local.aichangereviewer.editor.EditorReviewKeys
import dev.local.aichangereviewer.editor.HunkControl
import dev.local.aichangereviewer.editor.PendingHunks
import dev.local.aichangereviewer.editor.ReviewColors
import dev.local.aichangereviewer.editor.ReviewEditorBannerProvider
import dev.local.aichangereviewer.editor.ReviewFloatingToolbar
import dev.local.aichangereviewer.editor.HunkClusterOverlay
import dev.local.aichangereviewer.editor.ReviewToolbarOverlay
import dev.local.aichangereviewer.editor.ReviewTheme
import dev.local.aichangereviewer.editor.WordSpans
import dev.local.aichangereviewer.editor.ReviewNavigator
import dev.local.aichangereviewer.session.ChangeFilter
import dev.local.aichangereviewer.session.ChangeKind
import dev.local.aichangereviewer.session.FileChange
import dev.local.aichangereviewer.session.FileContent
import dev.local.aichangereviewer.session.HunkKind
import dev.local.aichangereviewer.session.ReviewHunk
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.toolwindow.ReviewToolWindowPanel
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import javax.imageio.ImageIO
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.swing.KeyStroke
import javax.swing.JLabel

class EditorReviewTest : BasePlatformTestCase() {
    private val createdEditors = ArrayList<Editor>()
    private var localRoot: VirtualFile? = null
    private var localIoRoot: File? = null

    override fun setUp() {
        super.setUp()
        service().notificationDelayMillis = 0
        service().externalRefreshIntervalMillis = 0
        service().maxFileBytes = ChangeFilter.DEFAULT_MAX_FILE_BYTES
        host()
    }

    override fun tearDown() {
        try {
            if (!project.isDisposed) {
                service().stopCapture()
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                for (editor in createdEditors) {
                    if (!editor.isDisposed) {
                        EditorFactory.getInstance().releaseEditor(editor)
                    }
                }
                createdEditors.clear()
                val root = localRoot
                if (root != null) {
                    WriteAction.run<Throwable> {
                        PsiTestUtil.removeContentEntry(module, root)
                    }
                }
            }
        } finally {
            localIoRoot?.deleteRecursively()
            localRoot = null
            localIoRoot = null
            super.tearDown()
        }
    }

    fun testPendingOrderAndProgressText() {
        val added = hunk("added", HunkKind.ADDED, 0, 4)
        val later = hunk("later", HunkKind.MODIFIED, 8, 12)
        val other = hunk("other", HunkKind.DELETED, 0, 0)
        val ordered = PendingHunks.ordered(
            listOf(
                change("/proj/b.txt", other),
                change("/proj/a.txt", later, added),
            ),
        )
        assertEquals(listOf("added", "later", "other"), ordered.map { it.hunk.id })
        assertEquals("2/5", PendingHunks.progressText(2, 5))
        assertEquals("0/0", PendingHunks.progressText(0, 0))
        assertEquals(1, PendingHunks.currentIndex(ordered, "/proj/a.txt", 0))
        assertEquals(2, PendingHunks.currentIndex(ordered, "/proj/a.txt", 8))
        assertEquals(3, PendingHunks.currentIndex(ordered, "/proj/b.txt", 0))
        assertEquals("2/3", PendingHunks.progressText(PendingHunks.currentIndex(ordered, "/proj/a.txt", 9), ordered.size))
    }

    fun testHighlightersInlaysAndUnchangedDocument() {
        val modified = file("src/green.txt", "alpha\nkeep\n")
        val inserted = file("src/added.txt", "a\nc\n")
        val removed = file("src/removed.txt", "a\nb\nc\n")
        service().startCapture()
        edit(modified, "ALPHA\nkeep\n")
        edit(inserted, "a\nb\nc\n")
        edit(removed, "a\nc\n")
        dispatch()

        val modifiedText = document(modified).text
        val insertedText = document(inserted).text
        val removedText = document(removed).text
        val modifiedEditor = openEditor(modified)
        val insertedEditor = openEditor(inserted)
        val removedEditor = openEditor(removed)
        dispatch()

        assertEquals(modifiedText, document(modified).text)
        assertEquals(insertedText, document(inserted).text)
        assertEquals(removedText, document(removed).text)

        val modifiedHunk = changeEnding("green.txt").hunks.single()
        assertEquals(HunkKind.MODIFIED, modifiedHunk.kind)
        val modifiedGreen = greens(modifiedEditor).single()
        assertEquals(modifiedHunk.id, modifiedGreen.getUserData(EditorReviewKeys.HUNK_ID))
        assertEquals(modifiedHunk.startOffset2, modifiedGreen.startOffset)
        assertEquals(document(modified).getLineEndOffset(modifiedHunk.endLine2 - 1), modifiedGreen.endOffset)
        val greenAttributes = modifiedGreen.getTextAttributes(modifiedEditor.colorsScheme)
        assertNotNull(greenAttributes)
        assertEquals(ReviewColors.lineTint(modifiedEditor, HunkKind.MODIFIED).rgb, greenAttributes!!.backgroundColor.rgb)
        assertEquals(255, greenAttributes.backgroundColor.alpha)
        val full = ReviewColors.modifiedBackground(modifiedEditor)
        val page = modifiedEditor.colorsScheme.defaultBackground
        val tint = greenAttributes.backgroundColor
        fun channelDistance(left: java.awt.Color, right: java.awt.Color): Int {
            return kotlin.math.abs(left.red - right.red) +
                kotlin.math.abs(left.green - right.green) +
                kotlin.math.abs(left.blue - right.blue)
        }
        assertTrue(channelDistance(tint, page) < channelDistance(full, page))
        assertEquals(
            ReviewColors.lineTint(modifiedEditor, HunkKind.MODIFIED).rgb,
            modifiedGreen.getErrorStripeMarkColor(modifiedEditor.colorsScheme)!!.rgb,
        )
        assertTrue(modifiedGreen.isThinErrorStripeMark)
        val words = modifiedEditor.markupModel.allHighlighters.filter {
            it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.WORD
        }
        assertTrue(words.isNotEmpty())
        assertEquals(ReviewColors.wordTint(modifiedEditor, HunkKind.MODIFIED).rgb, words.first().getTextAttributes(modifiedEditor.colorsScheme)!!.backgroundColor.rgb)
        val modifiedDeleted = deletedRenderers(modifiedEditor).single()
        assertTrue(modifiedDeleted.sourceText.contains("alpha"))
        assertFalse(document(modified).text.contains("alpha"))
        assertEquals(1, controls(modifiedEditor).size)

        val addedHunk = changeEnding("added.txt").hunks.single()
        assertEquals(HunkKind.ADDED, addedHunk.kind)
        assertEquals(addedHunk.startOffset2, greens(insertedEditor).single().startOffset)
        assertEquals(document(inserted).getLineEndOffset(addedHunk.endLine2 - 1), greens(insertedEditor).single().endOffset)
        assertTrue(deletedRenderers(insertedEditor).isEmpty())
        assertEquals(1, controls(insertedEditor).size)

        val removedHunk = changeEnding("removed.txt").hunks.single()
        assertEquals(HunkKind.DELETED, removedHunk.kind)
        assertTrue(greens(removedEditor).isEmpty())
        assertEquals(removedHunk.baselineText, deletedRenderers(removedEditor).single().sourceText)
        assertFalse(document(removed).text.contains("b"))
        assertTrue(
            removedEditor.markupModel.allHighlighters.any {
                it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.GUTTER &&
                    it.getUserData(EditorReviewKeys.HUNK_ID) == removedHunk.id
            },
        )
        val marks = host().decorations(modifiedEditor)
        assertNotNull(marks)
        assertEquals(modifiedHunk.id, marks!!.green.single().hunkId)
        assertEquals(modifiedHunk.baselineText, marks.deleted.single().text)
        val removedGutter = removedEditor.markupModel.allHighlighters.single {
            it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.GUTTER &&
                it.getUserData(EditorReviewKeys.HUNK_ID) == removedHunk.id
        }
        assertEquals(
            ReviewColors.deletedGutter(removedEditor).rgb,
            removedGutter.getErrorStripeMarkColor(removedEditor.colorsScheme)!!.rgb,
        )
    }

    fun testDeletedRendererDoesNotApplyStrikethrough() {
        val removed = file("src/strike.txt", "keep\nremove-me\n")
        service().startCapture()
        edit(removed, "keep\n")
        dispatch()
        val editor = openEditor(removed)
        dispatch()
        val inlay = editor.inlayModel.getBlockElementsInRange(0, editor.document.textLength)
            .single { it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.DELETED }
        val renderer = inlay.renderer as DeletedLinesRenderer
        val log = PaintLog()
        val image = BufferedImage(480, 64, BufferedImage.TYPE_INT_ARGB)
        val graphics = RecordingGraphics(image.createGraphics(), log)
        val strike = TextAttributes(Color.RED, Color.RED, Color.RED, EffectType.STRIKEOUT, Font.PLAIN)
        renderer.paint(inlay, graphics as Graphics, Rectangle(0, 0, 480, 40), strike)

        assertEquals(0, log.lines)
        assertEquals("remove-me", log.strings.single())
        assertEquals(editor.colorsScheme.defaultForeground.rgb, log.stringColors.single().rgb)
        assertEquals(ReviewColors.deletedForeground(editor).rgb, log.stringColors.single().rgb)
        assertEquals(ReviewColors.deletedBackground(editor).rgb, log.fills[0].color.rgb)
        assertTrue(log.fills[0].width >= 480)
        assertEquals(ReviewColors.deletedGutter(editor).rgb, log.fills[1].color.rgb)
        assertEquals(gutterBarWidth(), log.fills[1].width)
        val background = log.fills[0].color
        assertTrue(ReviewColors.reddish(background))
        assertFalse(background.rgb == Color(0x5C, 0x1F, 0x1A).rgb)
        assertFalse(background.rgb == Color(0xFF, 0xD7, 0xD5).rgb)
        val gutterMark = editor.markupModel.allHighlighters.single {
            it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.GUTTER
        }
        log.lines = 0
        log.fills.clear()
        gutterMark.lineMarkerRenderer!!.paint(editor, graphics, Rectangle(10, 4, 12, 18))
        assertEquals(0, log.lines)
        assertEquals(gutterBarWidth(), log.fills.single().width)
        assertEquals(ReviewColors.deletedGutter(editor).rgb, log.fills.single().color.rgb)
        graphics.dispose()
    }

    fun testDiffColorsFollowTheSchemeAndFallBackWhenNeutral() {
        val editor = openEditor(file("src/palette.txt", "one\n"))
        val schemeDeleted = editor.colorsScheme.getAttributes(DiffColors.DIFF_DELETED)?.backgroundColor
        val deleted = ReviewColors.deletedBackground(editor)
        if (schemeDeleted == null || !ReviewColors.reddish(schemeDeleted)) {
            val expected = if (ReviewColors.dark(editor)) {
                ReviewColors.fallbackDeletedBackgroundDark
            } else {
                ReviewColors.fallbackDeletedBackgroundLight
            }
            assertEquals(expected.rgb, deleted.rgb)
            val gutter = if (ReviewColors.dark(editor)) {
                ReviewColors.fallbackDeletedGutterDark
            } else {
                ReviewColors.fallbackDeletedGutterLight
            }
            assertEquals(gutter.rgb, ReviewColors.deletedGutter(editor).rgb)
        }
        assertTrue(ReviewColors.reddish(deleted))
        val inserted = editor.colorsScheme.getAttributes(DiffColors.DIFF_INSERTED)?.backgroundColor
        assertNotNull(inserted)
        assertEquals(inserted!!.rgb, ReviewColors.addedBackground(editor).rgb)
        val insertedStripe = editor.colorsScheme.getAttributes(DiffColors.DIFF_INSERTED)?.errorStripeColor
        assertNotNull(insertedStripe)
        assertEquals(insertedStripe!!.rgb, ReviewColors.addedGutter(editor).rgb)

        val soft = Color(0xE8, 0xC4, 0xC0)
        val stripe = Color(0xC4, 0x94, 0x90)
        val page = editor.colorsScheme.defaultBackground
        assertEquals(soft.rgb, ReviewColors.deletedBackgroundColor(soft, page, false).rgb)
        assertEquals(stripe.rgb, ReviewColors.deletedGutterColor(stripe, page, false).rgb)
        assertEquals(
            ReviewColors.fallbackDeletedBackgroundLight.rgb,
            ReviewColors.deletedBackgroundColor(Color(0xD6, 0xD6, 0xD6), page, false).rgb,
        )
        assertEquals(
            ReviewColors.fallbackDeletedBackgroundDark.rgb,
            ReviewColors.deletedBackgroundColor(null, page, true).rgb,
        )

        val neon = Color(0xFF, 0x18, 0x18)
        val tamed = ReviewColors.deletedBackgroundColor(neon, page, ReviewColors.dark(editor))
        assertTrue(ReviewColors.reddish(tamed))
        assertTrue(tamed.green > neon.green)
        assertTrue(tamed.blue > neon.blue)
        assertFalse(tamed.rgb == neon.rgb)
        assertEquals(editor.colorsScheme.defaultForeground.rgb, ReviewColors.deletedForeground(editor).rgb)
    }

    fun testAcceptRejectAndStopClearDecorations() {
        val file = file("src/two.txt", "alpha\nkeep\nbeta\n")
        service().startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        dispatch()
        val before = document(file).text
        val editor = openEditor(file)
        dispatch()
        val hunks = changeEnding("two.txt").hunks
        val alpha = hunks.single { it.currentText.contains("ALPHA") }
        val beta = hunks.single { it.currentText.contains("BETA") }
        assertEquals(2, greens(editor).size)

        assertTrue(service().acceptHunk(file.path, alpha.id) is dev.local.aichangereviewer.session.ReviewResult.Applied)
        dispatch()
        assertEquals(before, document(file).text)
        assertTrue(greens(editor).none { it.getUserData(EditorReviewKeys.HUNK_ID) == alpha.id })
        assertEquals(beta.id, greens(editor).single().getUserData(EditorReviewKeys.HUNK_ID))
        assertTrue(deletedRenderers(editor).none { it.sourceText.contains("alpha") })

        val reject = controls(editor).single()
        assertEquals(beta.id, reject.hunkId)
        reject.perform(project, HunkControl.REJECT)
        dispatch()
        assertTrue(document(file).text.contains("ALPHA"))
        assertTrue(document(file).text.contains("beta"))
        assertFalse(document(file).text.contains("BETA"))
        assertTrue(greens(editor).isEmpty())
        assertTrue(editor.inlayModel.getBlockElementsInRange(0, document(file).textLength).isEmpty())

        edit(file, "ALPHA\nkeep\nBETA\n")
        dispatch()
        assertFalse(greens(editor).isEmpty())
        service().stopCapture()
        dispatch()
        assertTrue(greens(editor).isEmpty())
        assertNull(host().decorations(editor))
        FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file, 0), true)
        dispatch()
        val banner = ReviewEditorBannerProvider.banner(project, file, selectedFileEditor(file))
        assertNull(banner)
    }

    fun testReleaseDisposesOneEditorAndKeepsTheOther() {
        val file = file("src/split.txt", "alpha\n")
        service().startCapture()
        edit(file, "ALPHA\n")
        dispatch()
        val first = openEditor(file)
        val second = openEditor(file)
        dispatch()
        val firstMarks = host().decorations(first)
        val secondMarks = host().decorations(second)
        assertNotNull(firstMarks)
        assertNotNull(secondMarks)
        assertFalse(firstMarks!!.disposed)
        assertEquals(1, firstMarks.green.size)

        EditorFactory.getInstance().releaseEditor(first)
        createdEditors.remove(first)
        assertTrue(firstMarks.disposed)
        assertNull(host().decorations(first))
        assertFalse(secondMarks!!.disposed)
        assertEquals(1, greens(second).size)
    }

    fun testNavigationCrossesFilesAndBannerShowsProgress() {
        val first = file("src/nav-a.txt", "alpha\nkeep\nbeta\n")
        val second = file("src/nav-b.txt", "z\n")
        service().startCapture()
        edit(first, "ALPHA\nkeep\nBETA\n")
        edit(second, "z\nNEW\n")
        dispatch()
        FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, first, 0), true)
        dispatch()

        assertEquals("1/3", ReviewNavigator.progressLabel(project))
        val toSecondHunk = ReviewNavigator.next(project)
        assertNotNull(toSecondHunk)
        settleNavigation { ReviewNavigator.progressLabel(project) == "2/3" }
        assertTrue(toSecondHunk!!.path.endsWith("/nav-a.txt"))
        assertTrue(toSecondHunk.hunk.currentText.contains("BETA"))
        assertEquals("2/3", ReviewNavigator.progressLabel(project))

        val toOtherFile = ReviewNavigator.next(project)
        assertNotNull(toOtherFile)
        settleNavigation { ReviewNavigator.progressLabel(project) == "3/3" }
        assertTrue(toOtherFile!!.path.endsWith("/nav-b.txt"))
        assertEquals(HunkKind.ADDED, toOtherFile.hunk.kind)
        val selected = FileEditorManager.getInstance(project).selectedEditor
        assertNotNull(selected)
        assertTrue(selected!!.file.path.endsWith("/nav-b.txt"))
        assertEquals("3/3", ReviewNavigator.progressLabel(project))

        val banner = ReviewEditorBannerProvider.banner(project, second, selected)
        assertNotNull(banner)
        val label = findProgress(banner!!)
        assertNotNull(label)
        assertEquals("3 of 3", label!!.text)
        assertTrue(buttonTexts(banner).containsAll(listOf("Accept file", "Reject file", "↑", "↓")))

        val wrapped = ReviewNavigator.next(project)
        assertNotNull(wrapped)
        assertTrue(wrapped!!.path.endsWith("/nav-a.txt"))
        settleNavigation { ReviewNavigator.progressLabel(project) == "1/3" }
        assertEquals("1/3", ReviewNavigator.progressLabel(project))
        val back = ReviewNavigator.previous(project)
        assertNotNull(back)
        assertTrue(back!!.path.endsWith("/nav-b.txt"))
        settleNavigation { ReviewNavigator.progressLabel(project) == "3/3" }
        assertEquals("3/3", ReviewNavigator.progressLabel(project))
    }

    fun testHighlightedLinesDoNotIncludeTheFollowingLine() {
        val modified = file("src/lines-modify.txt", "alpha\nkeep\n")
        val inserted = file("src/lines-add.txt", "a\nc\n")
        val eof = file("src/lines-eof.txt", "head")
        val removed = file("src/lines-del.txt", "a\nb\nc\n")
        val adjacent = file("src/lines-adjacent.txt", "one\ntwo\nkeep\n")
        service().startCapture()
        edit(modified, "ALPHA\nkeep\n")
        edit(inserted, "a\nb\nc\n")
        edit(eof, "head\nadded")
        edit(removed, "a\nc\n")
        edit(adjacent, "ONE\nTWO\nkeep\n")
        dispatch()

        val modifiedEditor = openEditor(modified)
        val insertedEditor = openEditor(inserted)
        val eofEditor = openEditor(eof)
        val removedEditor = openEditor(removed)
        val adjacentEditor = openEditor(adjacent)
        dispatch()

        val modifiedDoc = document(modified)
        assertEquals(setOf(0), coveredLines(modifiedEditor))
        assertEquals("ALPHA", modifiedDoc.text.substring(modifiedDoc.getLineStartOffset(0), modifiedDoc.getLineEndOffset(0)))
        assertEquals("keep", modifiedDoc.text.substring(modifiedDoc.getLineStartOffset(1), modifiedDoc.getLineEndOffset(1)))
        val modifiedHunk = changeEnding("lines-modify.txt").hunks.single()
        assertEquals(modifiedDoc.getLineEndOffset(0), greens(modifiedEditor).single().endOffset)
        assertEquals(modifiedDoc.getLineEndOffset(0), controlOffsets(modifiedEditor).single())
        assertEquals(modifiedHunk.endLine2, 1)

        val insertedDoc = document(inserted)
        assertEquals(setOf(1), coveredLines(insertedEditor))
        assertEquals("b", insertedDoc.text.substring(insertedDoc.getLineStartOffset(1), insertedDoc.getLineEndOffset(1)))
        assertEquals(insertedDoc.getLineEndOffset(1), controlOffsets(insertedEditor).single())

        val eofDoc = document(eof)
        assertFalse(eofDoc.text.endsWith("\n"))
        val eofHunks = changeEnding("lines-eof.txt").hunks
        val addedLine = eofDoc.lineCount - 1
        assertEquals("added", eofDoc.text.substring(eofDoc.getLineStartOffset(addedLine), eofDoc.getLineEndOffset(addedLine)))
        assertEquals(setOf(addedLine), coveredLines(eofEditor))
        assertEquals(1, eofHunks.size)
        assertEquals(addedLine, eofHunks.single().startLine2)
        assertEquals(eofDoc.textLength, controlOffsets(eofEditor).single())
        assertEquals(eofDoc.getLineEndOffset(addedLine), greens(eofEditor).single().endOffset)

        assertTrue(coveredLines(removedEditor).isEmpty())
        assertEquals(1, controlOffsets(removedEditor).size)

        val adjacentDoc = document(adjacent)
        assertEquals(setOf(0, 1), coveredLines(adjacentEditor))
        assertFalse(coveredLines(adjacentEditor).contains(2))
        assertEquals("keep", adjacentDoc.text.substring(adjacentDoc.getLineStartOffset(2), adjacentDoc.getLineEndOffset(2)))
        val adjacentEnds = greens(adjacentEditor).map { it.endOffset }.toSet()
        assertFalse(adjacentEnds.contains(adjacentDoc.getLineStartOffset(2)))
        val adjacentControls = controlOffsets(adjacentEditor)
        assertTrue(adjacentControls.isNotEmpty())
        assertTrue(adjacentControls.all { it == adjacentDoc.getLineEndOffset(0) || it == adjacentDoc.getLineEndOffset(1) })
        assertTrue(adjacentControls.all { it < adjacentDoc.getLineStartOffset(2) })
    }

    fun testFloatingCapsuleSurvivesEditorLayout() {
        val file = file("src/capsule.txt", "alpha\n")
        service().startCapture()
        edit(file, "ALPHA\n")
        val editor = openEditor(file)
        dispatch()
        val overlay = toolbarOverlay(editor)
        assertNotNull(overlay)
        val pane = overlay!!.parent
        assertNotNull(pane)
        pane!!.setBounds(0, 0, 640, 480)
        // Settle once. EditorImpl.doLayout stretches a marked layer to the pane
        // and collapses every other child to its preferred size. The capsule host
        // prefers 0×0, so an unmarked host oscillates: layout clears it, pin()
        // fills it, and the next layout clears it again.
        pane.doLayout()
        val resizes = java.util.concurrent.atomic.AtomicInteger()
        overlay.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) {
                resizes.incrementAndGet()
            }
        })
        repeat(6) {
            pane.doLayout()
        }
        assertEquals(pane.width, overlay.width)
        assertEquals(pane.height, overlay.height)
        assertTrue(overlay.width > 0)
        assertEquals(0, resizes.get())
        val label = findProgress(overlay)
        assertNotNull(label)
        assertEquals("1 of 1", label!!.text)
    }

    fun testReviewChromeStaysStableAcrossUpdates() {
        val file = file("src/stable.txt", "alpha\nkeep\nbeta\n")
        service().startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        val editor = openEditor(file)
        dispatch()
        val pane = toolbarOverlay(editor)!!.parent!!
        pane.setBounds(0, 0, 640, 480)
        pane.doLayout()
        dispatch()
        val before = chromeSnapshot(editor)
        val decorations = host().decorations(editor)
        assertNotNull(decorations)
        val change = changeEnding("stable.txt")
        repeat(8) {
            decorations!!.apply(change)
            pane.doLayout()
            dispatch()
        }
        val after = chromeSnapshot(editor)
        assertEquals(before.blockInlays, after.blockInlays)
        assertEquals(before.lineEndInlays, after.lineEndInlays)
        assertEquals(before.contentBottom, after.contentBottom)
        assertEquals(before.scrollbarHeight, after.scrollbarHeight)
        assertEquals(before.scrollbarMaximum, after.scrollbarMaximum)
        assertEquals(2, before.lineEndInlays)
        val bar = (editor as com.intellij.openapi.editor.ex.EditorEx).scrollPane.verticalScrollBar
        bar.setBounds(620, 0, 14, pane.height)
        repeat(6) {
            pane.doLayout()
        }
        assertEquals(pane.height, bar.height)
        assertEquals(0, bar.y)
        val cluster = pane.components.filterIsInstance<HunkClusterOverlay>().single()
        assertEquals(0, cluster.preferredSize.height)
        assertEquals(pane.width, cluster.width)
        assertEquals(pane.height, cluster.height)
        val controls = editor.inlayModel.getAfterLineEndElementsInRange(0, editor.document.textLength)
            .filter { it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.CONTROLS }
        assertEquals(2, controls.size)
        assertTrue(controls.all { it.widthInPixels > 8 })
        writeInlineActionShots(editor, controls.first().renderer as dev.local.aichangereviewer.editor.ReviewControlsRenderer)
    }

    private fun writeInlineActionShots(editor: Editor, renderer: dev.local.aichangereviewer.editor.ReviewControlsRenderer) {
        val dir = File("/opt/cursor/artifacts")
        dir.mkdirs()
        val live = BufferedImage(240, 40, BufferedImage.TYPE_INT_RGB)
        val liveGraphics = live.createGraphics()
        liveGraphics.color = Color(0x1E, 0x1F, 0x22)
        liveGraphics.fillRect(0, 0, live.width, live.height)
        liveGraphics.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        liveGraphics.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        liveGraphics.font = dev.local.aichangereviewer.editor.ReviewControlsRenderer.buttonFont(editor)
        renderer.paintChips(editor, liveGraphics, 8, 8, com.intellij.util.ui.JBUI.scale(18))
        liveGraphics.dispose()
        ImageIO.write(live, "png", File(dir, "inline-actions-after.png"))
        for (dark in listOf(false, true)) {
            val theme = if (dark) "dark" else "light"
            ImageIO.write(chipSample(crude = true, dark = dark), "png", File(dir, "inline-actions-before-$theme.png"))
            ImageIO.write(chipSample(crude = false, dark = dark), "png", File(dir, "inline-actions-after-$theme.png"))
        }
    }

    private fun chipSample(crude: Boolean, dark: Boolean): BufferedImage {
        val image = BufferedImage(220, 40, BufferedImage.TYPE_INT_RGB)
        val canvas = image.createGraphics()
        canvas.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        canvas.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        canvas.color = if (dark) Color(0x1E, 0x1F, 0x22) else Color.WHITE
        canvas.fillRect(0, 0, image.width, image.height)
        canvas.font = Font("Dialog", Font.PLAIN, if (crude) 13 else 12)
        val metrics = canvas.fontMetrics
        val labels = listOf("Accept" to true, "Reject" to false)
        var x = 8
        val height = if (crude) 22 else 18
        val y = (image.height - height) / 2
        val arc = if (crude) height else 4
        for ((label, accept) in labels) {
            val width = metrics.stringWidth(label) + if (crude) 20 else 12
            val fill = when {
                crude && accept && dark -> Color(0x1A, 0x5C, 0x38)
                crude && accept -> Color(0xD8, 0xF0, 0xE1)
                crude && dark -> Color(0x2A, 0x2E, 0x34)
                crude -> Color(0xF4, 0xF5, 0xF7)
                accept && dark -> dev.local.aichangereviewer.editor.ReviewColors.chipAcceptFillDark
                accept -> dev.local.aichangereviewer.editor.ReviewColors.chipAcceptFillLight
                else -> Color(0, 0, 0, 0)
            }
            val border = when {
                accept && dark -> dev.local.aichangereviewer.editor.ReviewColors.chipAcceptBorderDark
                accept -> dev.local.aichangereviewer.editor.ReviewColors.chipAcceptBorderLight
                dark -> dev.local.aichangereviewer.editor.ReviewColors.chipRejectBorderDark
                else -> dev.local.aichangereviewer.editor.ReviewColors.chipRejectBorderLight
            }
            val text = when {
                accept && dark -> dev.local.aichangereviewer.editor.ReviewColors.chipAcceptTextDark
                accept -> dev.local.aichangereviewer.editor.ReviewColors.chipAcceptTextLight
                dark -> dev.local.aichangereviewer.editor.ReviewColors.chipRejectTextDark
                else -> dev.local.aichangereviewer.editor.ReviewColors.chipRejectTextLight
            }
            if (fill.alpha != 0) {
                canvas.color = fill
                canvas.fillRoundRect(x, y, width, height, arc, arc)
            }
            canvas.color = if (crude && !accept) Color(0xD0, 0xD7, 0xDE) else border
            canvas.drawRoundRect(x, y, width - 1, height - 1, arc, arc)
            canvas.color = if (crude && accept) {
                if (dark) Color(0xD4, 0xF5, 0xE0) else Color(0x14, 0x5C, 0x32)
            } else {
                text
            }
            val textX = x + (width - metrics.stringWidth(label)) / 2
            val textY = y + (height - metrics.height) / 2 + metrics.ascent
            canvas.drawString(label, textX, textY)
            x += width + if (crude) 6 else 4
        }
        canvas.dispose()
        return image
    }

    fun testBannerProgressTextIsFullyVisible() {
        val file = file("src/banner.txt", "alpha\n")
        service().startCapture()
        edit(file, "ALPHA\n")
        dispatch()
        FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file, 0), true)
        dispatch()
        val banner = ReviewEditorBannerProvider.banner(project, file, selectedFileEditor(file))
        assertNotNull(banner)
        val label = findProgress(banner!!)
        assertNotNull(label)
        assertEquals(ReviewFloatingToolbar.caption("1/1"), label!!.text)
        assertEquals("1 of 1", label.text)
        assertFalse(label.text.contains("not saved"))
        assertTrue(label.accessibleContext.accessibleName.contains("not saved"))

        val width = maxOf(banner.preferredSize.width, label.preferredSize.width + 48)
        val height = maxOf(banner.preferredSize.height, label.preferredSize.height + banner.insets.top + banner.insets.bottom)
        banner.setSize(width, height)
        layoutTree(banner)
        val origin = originIn(label, banner)
        assertTrue(origin.x >= banner.insets.left)
        assertTrue(origin.y >= 0)
        assertTrue(label.width >= label.preferredSize.width)
        assertTrue(origin.x + label.width <= banner.width)
        assertTrue(origin.y + label.height <= banner.height)
    }

    fun testRejectSavesTheDocumentAndUndoLeavesItModified() {
        val file = localFile("src/dirty.txt", "alpha\nkeep\nbeta\n")
        service().startCapture()
        WriteAction.run<Throwable> {
            VfsUtil.saveText(file, "ALPHA\nkeep\nBETA\n")
        }
        dispatch()
        val change = changeEnding("dirty.txt")
        val alpha = change.hunks.single { it.currentText.contains("ALPHA") }
        val document = document(file)
        WriteAction.run<Throwable> {
            FileDocumentManager.getInstance().saveDocument(document)
        }
        assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(document))
        assertEquals("ALPHA\nkeep\nBETA\n", File(file.path).readText())

        FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, file, 0), true)
        dispatch()
        val before = ReviewEditorBannerProvider.banner(project, file, selectedFileEditor(file))
        assertNotNull(before)
        assertFalse(findProgress(before!!)!!.accessibleContext.accessibleName.contains("not saved"))

        assertTrue(service().rejectHunk(file.path, alpha.id) is dev.local.aichangereviewer.session.ReviewResult.Applied)
        dispatch()
        assertTrue(document.text.contains("alpha"))
        assertFalse(document.text.contains("ALPHA"))
        assertTrue(document.text.contains("BETA"))
        assertEquals(document.text, File(file.path).readText())
        assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(document))
        val after = ReviewEditorBannerProvider.banner(project, file, selectedFileEditor(file))
        assertNotNull(after)
        assertFalse(findProgress(after!!)!!.accessibleContext.accessibleName.contains("not saved"))

        val editor = selectedFileEditor(file)
        val undo = com.intellij.openapi.command.undo.UndoManager.getInstance(project)
        assertTrue(undo.isUndoAvailable(editor))
        undo.undo(editor)
        dispatch()
        assertTrue(document.text.contains("ALPHA"))
        assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(document))
    }

    fun testControlHitTestingRejectsOnlyThatHunk() {
        val file = file("src/hit.txt", "alpha\nkeep\nbeta\n")
        service().startCapture()
        edit(file, "ALPHA\nkeep\nBETA\n")
        dispatch()
        val editor = openEditor(file)
        dispatch()
        val alpha = changeEnding("hit.txt").hunks.single { it.currentText.contains("ALPHA") }
        val renderer = controls(editor).single { it.hunkId == alpha.id }
        val boxes = renderer.layout(editor)
        assertEquals(2, boxes.size)
        assertEquals(HunkControl.ACCEPT, renderer.controlAt(editor, boxes[0].x + 1))
        assertEquals(HunkControl.REJECT, renderer.controlAt(editor, boxes[1].x + 1))
        assertNull(renderer.controlAt(editor, -1))
        val widths = editor.inlayModel.getBlockElementsInRange(0, editor.document.textLength).map { it.widthInPixels }
        assertTrue(widths.isNotEmpty())
        assertTrue(widths.all { it <= 2 })

        val textBeforeHit = document(file).text
        renderer.perform(project, HunkControl.REJECT)
        assertFalse(textBeforeHit == document(file).text)
        assertTrue(document(file).text.contains("alpha"))
        assertFalse(document(file).text.contains("ALPHA"))
        assertTrue(document(file).text.contains("BETA"))
    }

    fun testShortcutsAndToolWindowLayout() {
        val next = ActionManager.getInstance().getAction(ReviewActionIds.NEXT_CHANGE)
        val previous = ActionManager.getInstance().getAction(ReviewActionIds.PREVIOUS_CHANGE)
        assertNotNull(next)
        assertNotNull(previous)
        assertTrue(hasAltPage(next.shortcutSet.shortcuts, KeyEvent.VK_PAGE_DOWN))
        assertTrue(hasAltPage(previous.shortcutSet.shortcuts, KeyEvent.VK_PAGE_UP))

        val file = file("src/click.txt", "keep\nalpha\n")
        val panel = ReviewToolWindowPanel(project)
        disposeOnTearDown(panel)
        service().startCapture()
        edit(file, "keep\nALPHA\n")
        dispatch()

        val actions = panel.reviewActions
        actions.setSize(200, 1000)
        val needed = actions.preferredSize.height
        assertTrue(needed < 160)
        assertTrue(actions.componentCount in 1..4)
        actions.setSize(200, needed.coerceAtLeast(1))
        actions.doLayout()
        for (index in 0 until actions.componentCount) {
            val child = actions.getComponent(index)
            assertTrue(child.x >= 0 && child.y >= 0)
            assertTrue(child.y + child.height <= actions.height + 1)
            assertTrue(child.x + child.width <= actions.width + 1)
        }

        panel.openListedChange(0)
        dispatch()
        val editor = FileEditorManager.getInstance(project).selectedEditor
        assertNotNull(editor)
        assertTrue(editor!!.file.path.endsWith("/click.txt"))
        val textEditor = editor as com.intellij.openapi.fileEditor.TextEditor
        assertEquals(1, textEditor.editor.caretModel.logicalPosition.line)
    }

    private fun hasAltPage(shortcuts: Array<com.intellij.openapi.actionSystem.Shortcut>, keyCode: Int): Boolean {
        val expected = KeyStroke.getKeyStroke(keyCode, InputEvent.ALT_DOWN_MASK)
        return shortcuts.any { shortcut ->
            shortcut is KeyboardShortcut && shortcut.firstKeyStroke == expected
        }
    }

    private fun service(): ReviewSessionService = project.service()

    private fun host(): EditorReviewHost = project.service()

    private fun dispatch() {
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    /**
     * A file that is not open yet is shown by requestOpenTextEditor, which posts
     * a coroutine. Pump until [ready] or the timeout, including when earlier tests
     * left events in the queue.
     */
    private fun settleNavigation(ready: () -> Boolean) {
        PlatformTestUtil.waitWithEventsDispatching("navigation", BooleanSupplier { ready() }, 15)
    }

    private fun file(path: String, text: String): VirtualFile {
        return myFixture.addFileToProject(path, text).virtualFile
    }

    private fun document(file: VirtualFile) = FileDocumentManager.getInstance().getDocument(file)!!

    private fun edit(file: VirtualFile, text: String) {
        val document = document(file)
        WriteCommandAction.runWriteCommandAction(project) {
            document.setText(text)
        }
    }

    private fun openEditor(file: VirtualFile): Editor {
        val editor = EditorFactory.getInstance().createEditor(document(file), project, file, false)
        createdEditors.add(editor)
        return editor
    }

    private fun changeEnding(suffix: String) = service().changes.single { it.path.endsWith("/$suffix") }

    private fun greens(editor: Editor) = editor.markupModel.allHighlighters.filter {
        it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.GREEN
    }

    private fun controls(editor: Editor) = editor.inlayModel.getAfterLineEndElementsInRange(0, editor.document.textLength)
        .filter { it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.CONTROLS }
        .map { it.renderer as dev.local.aichangereviewer.editor.ReviewControlsRenderer }

    private fun deletedRenderers(editor: Editor): List<DeletedLinesRenderer> {
        return editor.inlayModel.getBlockElementsInRange(0, editor.document.textLength)
            .filter { it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.DELETED }
            .map { it.renderer as DeletedLinesRenderer }
    }

    private fun selectedFileEditor(file: VirtualFile) = FileEditorManager.getInstance(project).getSelectedEditor(file)!!

    private data class ChromeSnapshot(
        val blockInlays: Int,
        val lineEndInlays: Int,
        val contentBottom: Int,
        val scrollbarHeight: Int,
        val scrollbarMaximum: Int,
    )

    private fun chromeSnapshot(editor: Editor): ChromeSnapshot {
        val length = editor.document.textLength
        val end = editor.visualPositionToXY(editor.offsetToVisualPosition(length))
        val bar = (editor as com.intellij.openapi.editor.ex.EditorEx).scrollPane.verticalScrollBar
        return ChromeSnapshot(
            blockInlays = editor.inlayModel.getBlockElementsInRange(0, length).size,
            lineEndInlays = editor.inlayModel.getAfterLineEndElementsInRange(0, length).size,
            contentBottom = end.y + editor.lineHeight,
            scrollbarHeight = bar.height,
            scrollbarMaximum = bar.maximum,
        )
    }

    private fun toolbarOverlay(editor: Editor): ReviewToolbarOverlay? {
        val pending = ArrayDeque<java.awt.Component>()
        pending.add(editor.component)
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (current is ReviewToolbarOverlay) {
                return current
            }
            if (current is java.awt.Container) {
                for (child in current.components) {
                    pending.add(child)
                }
            }
        }
        return null
    }

    private fun findProgress(root: java.awt.Component): JLabel? {
        if (root is JLabel && root.name == ReviewEditorBannerProvider.PROGRESS_NAME) {
            return root
        }
        if (root is java.awt.Container) {
            for (child in root.components) {
                val found = findProgress(child)
                if (found != null) {
                    return found
                }
            }
        }
        return null
    }

    private fun buttonTexts(root: java.awt.Component): List<String> {
        val texts = ArrayList<String>()
        if (root is javax.swing.AbstractButton) {
            texts.add(root.text)
        }
        if (root is com.intellij.ui.HyperlinkLabel) {
            texts.add(root.text)
        }
        if (root is java.awt.Container) {
            for (child in root.components) {
                texts.addAll(buttonTexts(child))
            }
        }
        return texts
    }

    private fun coveredLines(editor: Editor): Set<Int> {
        val document = editor.document
        return greens(editor).flatMap { highlighter ->
            val startLine = document.getLineNumber(highlighter.startOffset.coerceAtMost(document.textLength))
            val end = highlighter.endOffset
            val endLine = when {
                end <= highlighter.startOffset -> startLine
                end >= document.textLength -> document.lineCount - 1
                else -> document.getLineNumber(end)
            }
            (startLine..endLine).toList()
        }.toSet()
    }

    private fun controlOffsets(editor: Editor): List<Int> {
        return editor.inlayModel.getAfterLineEndElementsInRange(0, editor.document.textLength)
            .filter { it.getUserData(EditorReviewKeys.ROLE) == EditorReviewKeys.CONTROLS }
            .map { it.offset }
    }

    private fun gutterBarWidth(): Int {
        return com.intellij.util.ui.JBUI.scale(ReviewTheme.GUTTER_PX).coerceAtLeast(2)
    }

    fun testWordSpansStayInsideTheChangedSlice() {
        val changed = WordSpans.inAfter("alpha keep", "ALPHA keep")
        assertTrue(changed.isNotEmpty())
        assertTrue(changed.all { (start, end) -> start < end && end <= "alpha keep".length })
        assertTrue(WordSpans.inBefore("alpha keep", "ALPHA keep").isNotEmpty())
        assertTrue(WordSpans.inAfter("same", "same").isEmpty())
        assertTrue(WordSpans.inAfter("", "added").isEmpty())
    }

    private fun layoutTree(component: java.awt.Component) {
        if (component is java.awt.Container) {
            component.doLayout()
            for (child in component.components) {
                layoutTree(child)
            }
        }
    }

    private fun originIn(component: java.awt.Component, root: java.awt.Component): java.awt.Point {
        var x = 0
        var y = 0
        var current: java.awt.Component? = component
        while (current != null && current !== root) {
            x += current.x
            y += current.y
            current = current.parent
        }
        return java.awt.Point(x, y)
    }

    private fun ensureLocalRoot(): VirtualFile {
        localRoot?.let { return it }
        val io = File(System.getProperty("java.io.tmpdir"), "acr-m3-${System.nanoTime()}")
        io.mkdirs()
        localIoRoot = io
        val root = WriteAction.compute<VirtualFile, Throwable> {
            val found = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(io)
            assertNotNull(found)
            PsiTestUtil.addContentRoot(module, found!!)
            found
        }
        localRoot = root
        return root
    }

    private fun localFile(relative: String, text: String): VirtualFile {
        val ioRoot = localIoRoot ?: run {
            ensureLocalRoot()
            localIoRoot!!
        }
        val io = File(ioRoot, relative)
        io.parentFile.mkdirs()
        io.writeText(text)
        return WriteAction.compute<VirtualFile, Throwable> {
            val found = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(io)
            assertNotNull(found)
            found!!
        }
    }

    private fun hunk(id: String, kind: HunkKind, start: Int, end: Int): ReviewHunk {
        return ReviewHunk(
            id = id,
            kind = kind,
            startLine1 = 0,
            endLine1 = 1,
            startLine2 = 0,
            endLine2 = 1,
            startOffset1 = start,
            endOffset1 = end,
            startOffset2 = start,
            endOffset2 = end,
            baselineText = id,
            currentText = if (kind == HunkKind.DELETED) "" else id,
        )
    }

    private fun change(path: String, vararg hunks: ReviewHunk): FileChange {
        return FileChange(
            path = path,
            originalPath = path,
            baseline = FileContent.Text("baseline"),
            current = FileContent.Text("current"),
            kind = ChangeKind.MODIFIED,
            firstChangedAt = 0,
            lastChangedAt = 0,
            hunks = hunks.toList(),
        )
    }
}

private class PaintFill(val color: Color, val width: Int)

private class PaintLog {
    var lines: Int = 0
    val fills = ArrayList<PaintFill>()
    val strings = ArrayList<String>()
    val stringColors = ArrayList<Color>()
}

/**
 * Records [Graphics.drawLine] and the colors used for fills and strings.
 * Only the calls made by the deleted-line renderer are implemented.
 */
private class RecordingGraphics(
    private val delegate: Graphics2D,
    private val log: PaintLog,
) : Graphics2D() {
    override fun create(): Graphics = RecordingGraphics(delegate.create() as Graphics2D, log)

    override fun drawLine(x1: Int, y1: Int, x2: Int, y2: Int) {
        log.lines += 1
    }

    override fun fillRect(x: Int, y: Int, width: Int, height: Int) {
        log.fills.add(PaintFill(color, width))
        delegate.fillRect(x, y, width, height)
    }

    override fun drawString(text: String, x: Int, y: Int) {
        log.strings.add(text)
        log.stringColors.add(color)
        delegate.drawString(text, x, y)
    }

    override fun setColor(color: Color?) {
        delegate.color = color
    }

    override fun getColor(): Color = delegate.color

    override fun setFont(font: Font?) {
        delegate.font = font
    }

    override fun getFont(): Font = delegate.font

    override fun getFontMetrics(font: Font): java.awt.FontMetrics = delegate.getFontMetrics(font)

    override fun setRenderingHint(hintKey: java.awt.RenderingHints.Key, hintValue: Any?) {
        delegate.setRenderingHint(hintKey, hintValue)
    }

    override fun dispose() {
        delegate.dispose()
    }

    override fun translate(x: Int, y: Int) = unsupported()
    override fun setPaintMode() = unsupported()
    override fun setXORMode(color: Color?) = unsupported()
    override fun getClipBounds(): Rectangle = delegate.clipBounds
    override fun clipRect(x: Int, y: Int, width: Int, height: Int) = unsupported()
    override fun setClip(x: Int, y: Int, width: Int, height: Int) = unsupported()
    override fun getClip(): java.awt.Shape? = delegate.clip
    override fun setClip(clip: java.awt.Shape?) = unsupported()
    override fun copyArea(x: Int, y: Int, width: Int, height: Int, dx: Int, dy: Int) = unsupported()
    override fun clearRect(x: Int, y: Int, width: Int, height: Int) = unsupported()
    override fun drawRoundRect(x: Int, y: Int, width: Int, height: Int, arcWidth: Int, arcHeight: Int) = unsupported()
    override fun fillRoundRect(x: Int, y: Int, width: Int, height: Int, arcWidth: Int, arcHeight: Int) {
        log.fills.add(PaintFill(color, width))
        delegate.fillRoundRect(x, y, width, height, arcWidth, arcHeight)
    }
    override fun drawOval(x: Int, y: Int, width: Int, height: Int) = unsupported()
    override fun fillOval(x: Int, y: Int, width: Int, height: Int) = unsupported()
    override fun drawArc(x: Int, y: Int, width: Int, height: Int, startAngle: Int, arcAngle: Int) = unsupported()
    override fun fillArc(x: Int, y: Int, width: Int, height: Int, startAngle: Int, arcAngle: Int) = unsupported()
    override fun drawPolyline(xPoints: IntArray, yPoints: IntArray, nPoints: Int) = unsupported()
    override fun drawPolygon(xPoints: IntArray, yPoints: IntArray, nPoints: Int) = unsupported()
    override fun fillPolygon(xPoints: IntArray, yPoints: IntArray, nPoints: Int) {
        delegate.fillPolygon(xPoints, yPoints, nPoints)
    }
    override fun drawString(iterator: java.text.AttributedCharacterIterator, x: Int, y: Int) = unsupported()
    override fun drawImage(image: java.awt.Image, x: Int, y: Int, observer: java.awt.image.ImageObserver?): Boolean = unsupported()
    override fun drawImage(image: java.awt.Image, x: Int, y: Int, width: Int, height: Int, observer: java.awt.image.ImageObserver?): Boolean = unsupported()
    override fun drawImage(image: java.awt.Image, x: Int, y: Int, bgcolor: Color?, observer: java.awt.image.ImageObserver?): Boolean = unsupported()
    override fun drawImage(image: java.awt.Image, x: Int, y: Int, width: Int, height: Int, bgcolor: Color?, observer: java.awt.image.ImageObserver?): Boolean = unsupported()
    override fun drawImage(image: java.awt.Image, dx1: Int, dy1: Int, dx2: Int, dy2: Int, sx1: Int, sy1: Int, sx2: Int, sy2: Int, observer: java.awt.image.ImageObserver?): Boolean = unsupported()
    override fun drawImage(image: java.awt.Image, dx1: Int, dy1: Int, dx2: Int, dy2: Int, sx1: Int, sy1: Int, sx2: Int, sy2: Int, bgcolor: Color?, observer: java.awt.image.ImageObserver?): Boolean = unsupported()
    override fun draw(shape: java.awt.Shape) = unsupported()
    override fun drawImage(image: java.awt.Image, xform: java.awt.geom.AffineTransform, observer: java.awt.image.ImageObserver?): Boolean = unsupported()
    override fun drawImage(image: BufferedImage, op: java.awt.image.BufferedImageOp, x: Int, y: Int) = unsupported()
    override fun drawRenderedImage(image: java.awt.image.RenderedImage, xform: java.awt.geom.AffineTransform) = unsupported()
    override fun drawRenderableImage(image: java.awt.image.renderable.RenderableImage, xform: java.awt.geom.AffineTransform) = unsupported()
    override fun drawString(text: String, x: Float, y: Float) = unsupported()
    override fun drawString(iterator: java.text.AttributedCharacterIterator, x: Float, y: Float) = unsupported()
    override fun drawGlyphVector(g: java.awt.font.GlyphVector, x: Float, y: Float) = unsupported()
    override fun fill(shape: java.awt.Shape) = unsupported()
    override fun hit(rect: Rectangle, shape: java.awt.Shape, onStroke: Boolean): Boolean = unsupported()
    override fun getDeviceConfiguration(): java.awt.GraphicsConfiguration = delegate.deviceConfiguration
    override fun setComposite(comp: java.awt.Composite) {
        delegate.composite = comp
    }
    override fun setPaint(paint: java.awt.Paint) = unsupported()
    override fun setStroke(stroke: java.awt.Stroke) = unsupported()
    override fun getRenderingHint(hintKey: java.awt.RenderingHints.Key): Any? = delegate.getRenderingHint(hintKey)
    override fun setRenderingHints(hints: Map<*, *>?) = unsupported()
    override fun addRenderingHints(hints: Map<*, *>?) = unsupported()
    override fun getRenderingHints(): java.awt.RenderingHints = delegate.renderingHints
    override fun translate(tx: Double, ty: Double) = unsupported()
    override fun rotate(theta: Double) = unsupported()
    override fun rotate(theta: Double, x: Double, y: Double) = unsupported()
    override fun scale(sx: Double, sy: Double) = unsupported()
    override fun shear(shx: Double, shy: Double) = unsupported()
    override fun transform(xform: java.awt.geom.AffineTransform) = unsupported()
    override fun setTransform(xform: java.awt.geom.AffineTransform) = unsupported()
    override fun getTransform(): java.awt.geom.AffineTransform = delegate.transform
    override fun getPaint(): java.awt.Paint = delegate.paint
    override fun getComposite(): java.awt.Composite = delegate.composite
    override fun setBackground(color: Color?) = unsupported()
    override fun getBackground(): Color = delegate.background
    override fun getStroke(): java.awt.Stroke = delegate.stroke
    override fun clip(shape: java.awt.Shape) = unsupported()
    override fun getFontRenderContext(): java.awt.font.FontRenderContext = delegate.fontRenderContext

    private fun unsupported(): Nothing = throw UnsupportedOperationException("not used by DeletedLinesRenderer")
}
