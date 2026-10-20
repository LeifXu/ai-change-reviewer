package dev.local.aichangereviewer.toolwindow

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.JBSplitter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.local.aichangereviewer.editor.EditorReviewHost
import dev.local.aichangereviewer.editor.Motion
import dev.local.aichangereviewer.editor.MotionGate
import dev.local.aichangereviewer.editor.ReviewColors
import dev.local.aichangereviewer.editor.ReviewDiff
import dev.local.aichangereviewer.external.AgentTurnLog
import dev.local.aichangereviewer.external.ReviewBalloons
import dev.local.aichangereviewer.session.CaptureState
import dev.local.aichangereviewer.session.CaptureStateListener
import dev.local.aichangereviewer.session.FileChange
import dev.local.aichangereviewer.session.HunkKind
import dev.local.aichangereviewer.session.HunkStatus
import dev.local.aichangereviewer.session.ReviewHunk
import dev.local.aichangereviewer.session.ReviewSessionService
import dev.local.aichangereviewer.session.SessionFiles
import dev.local.aichangereviewer.session.SessionListener
import dev.local.aichangereviewer.session.SessionSnapshot
import dev.local.aichangereviewer.session.label
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JComponent
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.Timer
import kotlin.math.abs

/**
 * Native tool-window body: capture state, changed files, and the hunks of the selected file.
 *
 * Per-hunk and per-file actions sit on the hovered row. The footer keeps one primary
 * Accept all, a secondary Reject all, and an overflow menu. Session ids stay on the
 * header tooltip. Opening a hunk uses [OpenFileDescriptor].
 */
class ReviewToolWindowPanel(private val project: Project) : JBPanel<ReviewToolWindowPanel>(BorderLayout()), Disposable {

    private val projectNameLabel = JBLabel()
    private val captureStateLabel = JBLabel()
    private val sessionLabel = JBLabel()
    private val changeCountLabel = JBLabel()
    private val progressLabel = JBLabel()
    private val turnsLabel = JBLabel()
    private val visualProgress = JBLabel()
    private val captureDot = CaptureDot()
    private val progressBar = ThinProgress()
    private val statusChip = StatusChip()
    private val captureButton = PillButton("Start", emphasized = true)
    private var barValue = 0
    private var barTarget = 0
    private val chromeTimer = Timer(Motion.FRAME_MS) { onChromeTick() }
    private var hunksExpanded = true
    private var splitTarget = 0.42f
    private var filePressWasSelected = false
    private val listModel = DefaultListModel<String>()
    private val changeList = JBList(listModel)
    private val hunkModel = DefaultListModel<String>()
    private val hunkList = JBList(hunkModel)
    private val hunkIds = ArrayList<String>()
    private val acceptSessionButton = PillButton("Accept all", emphasized = true)
    private val rejectSessionButton = PillButton("Reject all", emphasized = false)
    private val moreButton = PillButton("···", emphasized = false)
    private val reviewActionPanel = JBPanel<JBPanel<*>>(WrapLayout())
    private val fade = HashMap<String, Float>()
    private val fadeTarget = HashMap<String, Float>()
    private var snapshot = emptySnapshot()
    private var selectedPath: String? = null
    private var selectedHunkId: String? = null
    private var rendering = false
    private var disposed = false
    private var showingEmpty = true
    private val center = JBPanel<JBPanel<*>>(BorderLayout())
    private val filesSection = JBPanel<JBPanel<*>>(BorderLayout())
    private val hunksSection = JBPanel<JBPanel<*>>(BorderLayout())
    private val splitter = JBSplitter(true, 0.36f, 0.24f, 0.62f)

    internal val projectNameText: String
        get() = projectNameLabel.text

    internal val captureStateText: String
        get() = captureStateLabel.text

    internal val sessionText: String
        get() = sessionLabel.text

    internal val changeCountText: String
        get() = changeCountLabel.text

    internal val progressText: String
        get() = progressLabel.text

    internal val turnsText: String
        get() = turnsLabel.text

    internal val changeRows: List<String>
        get() = List(listModel.size()) { index -> listModel.getElementAt(index) }

    internal val hunkRows: List<String>
        get() = List(hunkModel.size()) { index -> hunkModel.getElementAt(index) }

    internal val reviewActions: JComponent
        get() = reviewActionPanel

    init {
        border = JBUI.Borders.empty(8, 8, 6, 8)
        background = UIUtil.getPanelBackground()
        isOpaque = true
        preferredSize = JBUI.size(420, 520)

        changeList.visibleRowCount = 4
        changeList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        changeList.cellRenderer = FileChangeRenderer(project)
        changeList.fixedCellHeight = JBUI.scale(58)
        styleList(changeList)
        hunkList.emptyText.text = "No hunks in this file"
        hunkList.visibleRowCount = 5
        hunkList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        hunkList.cellRenderer = HunkRenderer()
        hunkList.fixedCellHeight = JBUI.scale(84)
        styleList(hunkList)
        chromeTimer.isRepeats = true

        captureStateLabel.font = UIUtil.getLabelFont().deriveFont(java.awt.Font.PLAIN)
        statusChip.add(captureDot)
        statusChip.add(captureStateLabel)
        captureButton.addActionListener { toggleCapture() }
        val topRow = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            isOpaque = false
            add(statusChip, BorderLayout.WEST)
            add(captureButton, BorderLayout.EAST)
        }
        visualProgress.foreground = ReviewColors.captionText
        visualProgress.font = dev.local.aichangereviewer.editor.ReviewTheme.semibold()
        val progressRow = JBPanel<JBPanel<*>>(BorderLayout(JBUI.scale(8), 0)).apply {
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
            add(visualProgress, BorderLayout.NORTH)
            add(progressBar, BorderLayout.SOUTH)
        }
        turnsLabel.foreground = ReviewColors.mutedText
        turnsLabel.font = UIUtil.getLabelFont().deriveFont(UIUtil.getLabelFont().size2D - 1f)
        turnsLabel.alignmentX = LEFT_ALIGNMENT
        val headerBody = JBPanel<JBPanel<*>>().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            add(topRow)
            add(Box.createVerticalStrut(JBUI.scale(8)))
            add(progressRow)
            add(Box.createVerticalStrut(JBUI.scale(2)))
            add(turnsLabel)
        }
        topRow.alignmentX = LEFT_ALIGNMENT
        topRow.maximumSize = java.awt.Dimension(Int.MAX_VALUE, JBUI.scale(40))
        progressRow.alignmentX = LEFT_ALIGNMENT
        progressRow.maximumSize = java.awt.Dimension(Int.MAX_VALUE, JBUI.scale(28))
        val header = HeaderCard()
        header.add(headerBody, BorderLayout.CENTER)

        filesSection.isOpaque = true
        filesSection.background = UIUtil.getPanelBackground()
        filesSection.minimumSize = JBUI.size(160, 96)
        filesSection.add(sectionTitle("Files"), BorderLayout.NORTH)
        filesSection.add(scroll(changeList), BorderLayout.CENTER)
        hunksSection.isOpaque = true
        hunksSection.background = UIUtil.getPanelBackground()
        hunksSection.add(sectionTitle("Hunks"), BorderLayout.NORTH)
        hunksSection.add(scroll(hunkList), BorderLayout.CENTER)
        splitter.dividerWidth = JBUI.scale(10)
        splitter.firstComponent = filesSection
        center.isOpaque = false
        center.add(splitter, BorderLayout.CENTER)

        reviewActionPanel.isOpaque = false
        reviewActionPanel.border = JBUI.Borders.empty(8, 4, 2, 4)
        reviewActionPanel.add(acceptSessionButton)
        reviewActionPanel.add(rejectSessionButton)
        reviewActionPanel.add(moreButton)
        moreButton.toolTipText = "More actions"
        acceptSessionButton.addActionListener { service().acceptSession() }
        rejectSessionButton.addActionListener { service().rejectSession() }
        moreButton.addActionListener { showOverflow() }

        add(header, BorderLayout.NORTH)
        add(center, BorderLayout.CENTER)
        add(reviewActionPanel, BorderLayout.SOUTH)
        project.service<EditorReviewHost>()

        changeList.addListSelectionListener { event ->
            if (rendering || event.valueIsAdjusting) {
                return@addListSelectionListener
            }
            val index = changeList.selectedIndex
            selectedPath = snapshot.changes.getOrNull(index)?.path
            selectedHunkId = null
            renderHunks()
        }
        hunkList.addListSelectionListener { event ->
            if (rendering || event.valueIsAdjusting) {
                return@addListSelectionListener
            }
            val index = hunkList.selectedIndex
            selectedHunkId = hunkIds.getOrNull(index)
        }
        installHover(changeList, file = true)
        installHover(hunkList, file = false)

        val bus = project.messageBus.connect(this)
        bus.subscribe(
            ReviewSessionService.TOPIC,
            CaptureStateListener { renderLater(currentSnapshot()) },
        )
        bus.subscribe(
            ReviewSessionService.SESSION_TOPIC,
            SessionListener { next -> renderLater(next) },
        )
        render(currentSnapshot())
    }

    override fun dispose() {
        disposed = true
        chromeTimer.stop()
        log.debug("Disposed AI Change Reviewer tool window for '${project.name}'")
    }

    private fun service(): ReviewSessionService = project.service()

    private fun currentSnapshot(): SessionSnapshot = service().snapshot()

    private fun toggleCapture() {
        if (snapshot.state == CaptureState.CAPTURING) {
            service().stopCapture()
        } else {
            service().startCapture()
        }
    }

    private fun openSelectedHunk() {
        val change = selectedChange() ?: return
        val hunk = selectedHunk() ?: return
        openHunk(change, hunk)
    }

    private fun showSelectedDiff() {
        val change = selectedChange() ?: return
        ReviewDiff.show(project, change)
    }

    internal fun openListedChange(index: Int) {
        val change = snapshot.changes.getOrNull(index) ?: return
        val hunk = change.hunks.minWithOrNull(
            compareBy<ReviewHunk>({ it.startOffset2 }, { it.startOffset1 }, { it.id }),
        ) ?: return
        openHunk(change, hunk)
    }

    private fun openHunk(change: FileChange, hunk: ReviewHunk) {
        val file = SessionFiles.find(change.path) ?: return
        val line = when (hunk.kind) {
            HunkKind.DELETED -> hunk.startLine1
            else -> hunk.startLine2
        }
        OpenFileDescriptor(project, file, line.coerceAtLeast(0), 0).navigate(true)
    }

    private fun selectedChange(): FileChange? {
        val path = selectedPath ?: return null
        return snapshot.changes.firstOrNull { it.path == path }
    }

    private fun selectedHunk(): ReviewHunk? {
        val hunkId = selectedHunkId ?: return null
        return selectedChange()?.hunks?.firstOrNull { it.id == hunkId }
    }

    private fun renderLater(snapshot: SessionSnapshot) {
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) {
            render(snapshot)
        } else {
            application.invokeLater {
                if (!disposed && !project.isDisposed) {
                    render(snapshot)
                }
            }
        }
    }

    private fun render(snapshot: SessionSnapshot) {
        this.snapshot = snapshot
        rendering = true
        try {
            projectNameLabel.text = "Project: ${project.name}"
            captureStateLabel.text = snapshot.state.label()
            sessionLabel.text = "Session: ${snapshot.sessionId ?: "(none)"}"
            changeCountLabel.text = "Changes: ${snapshot.changes.size}"
            progressLabel.text = snapshot.progress.label()
            val turn = turnsLine(snapshot.sessionId)
            turnsLabel.text = turn
            turnsLabel.isVisible = turn.isNotEmpty()
            statusChip.toolTipText = sessionLabel.text
            val reviewed = snapshot.progress.reviewed
            val total = snapshot.progress.total
            visualProgress.text = if (total == 0) "0 reviewed" else "$reviewed of $total reviewed"
            styleCapture(snapshot.state)
            captureDot.active = snapshot.state == CaptureState.CAPTURING
            val fraction = if (total == 0) 0f else reviewed.toFloat() / total.toFloat()
            barTarget = (fraction.coerceIn(0f, 1f) * 1000f).toInt()
            if (!MotionGate.active(project)) {
                barValue = barTarget
                progressBar.fraction = barValue / 1000f
                progressBar.repaint()
                captureDot.phase = 1f
                chromeTimer.stop()
            } else {
                kickChrome()
            }
            val empty = snapshot.changes.isEmpty() && snapshot.skipped.isEmpty()
            renderEmpty(snapshot.state, empty)
            showBody(empty)
            listModel.clear()
            val stats = ArrayList<String>()
            for (change in snapshot.changes) {
                listModel.addElement(fileRow(change))
                stats.add(diffStat(change))
            }
            for (skipped in snapshot.skipped) {
                listModel.addElement(skippedRow(skipped))
                stats.add("")
            }
            changeList.putClientProperty(FILE_STATS, stats)
            val index = snapshot.changes.indexOfFirst { it.path == selectedPath }
            val select = when {
                index >= 0 -> index
                snapshot.changes.isNotEmpty() -> 0
                else -> -1
            }
            if (select >= 0) {
                selectedPath = snapshot.changes[select].path
                changeList.selectedIndex = select
                changeList.ensureIndexIsVisible(select)
            } else {
                selectedPath = null
                changeList.clearSelection()
            }
            renderHunks()
            updateFooter()
        } finally {
            rendering = false
        }
    }

    private fun renderHunks() {
        val change = selectedChange()
        hunkModel.clear()
        hunkIds.clear()
        if (change == null) {
            selectedHunkId = null
            publishAlphas(emptyList())
            return
        }
        val hunks = change.hunks.sortedWith(compareBy({ it.startOffset2 }, { it.startOffset1 }, { it.id }))
        val alphas = ArrayList<Float>(hunks.size)
        val seen = HashSet<String>()
        for (hunk in hunks) {
            hunkIds.add(hunk.id)
            hunkModel.addElement(
                "${hunk.lineLabel()}  ${hunk.kind}  ${hunk.status}  ${hunk.preview()}\u001f${miniDiff(hunk)}",
            )
            seen.add(hunk.id)
            alphas.add(fadeFor(hunk))
        }
        fade.keys.retainAll(seen)
        fadeTarget.keys.retainAll(seen)
        publishAlphas(alphas)
        val index = hunks.indexOfFirst { it.id == selectedHunkId }
        rendering = true
        try {
            if (index >= 0) {
                hunkList.selectedIndex = index
            } else if (hunks.isNotEmpty()) {
                selectedHunkId = hunks[0].id
                hunkList.selectedIndex = 0
            } else {
                selectedHunkId = null
                hunkList.clearSelection()
            }
        } finally {
            rendering = false
        }
    }

    private fun updateFooter() {
        val sessionPending = snapshot.changes.any { it.hunks.isNotEmpty() }
        acceptSessionButton.isEnabled = sessionPending
        rejectSessionButton.isEnabled = sessionPending
    }

    private fun fadeFor(hunk: ReviewHunk): Float {
        val target = if (hunk.status == HunkStatus.PENDING) 1f else 0.58f
        val known = fade.containsKey(hunk.id)
        if (!known || !MotionGate.active(project)) {
            fade[hunk.id] = target
        }
        fadeTarget[hunk.id] = target
        if (known && abs((fade[hunk.id] ?: target) - target) > 0.02f) {
            kickChrome()
        }
        return fade[hunk.id] ?: target
    }

    private fun publishAlphas(alphas: List<Float>) {
        hunkList.putClientProperty(ROW_ALPHA, alphas)
        hunkList.repaint()
    }

    private fun turnsLine(sessionId: String?): String {
        val turns = project.service<AgentTurnLog>().turns(sessionId)
        if (turns.isEmpty()) {
            return ""
        }
        val last = turns.last()
        val files = last.filesChanged.size
        if (files <= 0) {
            return "Last turn · ${ReviewBalloons.sourceLabel(last.source)} · no new changes"
        }
        val fileWord = if (files == 1) "file" else "files"
        return "Last turn · ${ReviewBalloons.sourceLabel(last.source)} · $files $fileWord"
    }

    private fun skippedRow(skipped: dev.local.aichangereviewer.session.SkippedFile): String {
        val prefix = project.basePath?.trimEnd('/')?.plus("/")
        val label = if (prefix != null && skipped.path.startsWith(prefix)) {
            skipped.path.removePrefix(prefix)
        } else {
            skipped.path
        }
        return "$label  SKIPPED  ${skipped.reason}"
    }

    private fun diffStat(change: FileChange): String {
        var added = 0
        var removed = 0
        for (hunk in change.hunks) {
            val plus = visualLineCount(hunk.currentText)
            val minus = visualLineCount(hunk.baselineText)
            when (hunk.kind) {
                HunkKind.ADDED -> added += plus
                HunkKind.DELETED -> removed += minus
                HunkKind.MODIFIED -> {
                    added += plus
                    removed += minus
                }
            }
        }
        return "+$added −$removed"
    }

    private fun visualLineCount(text: String): Int {
        if (text.isEmpty()) {
            return 0
        }
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val parts = normalized.split('\n')
        val lines = if (parts.size > 1 && parts.last().isEmpty()) parts.dropLast(1) else parts
        return lines.size
    }

    private fun miniDiff(hunk: ReviewHunk): String {
        val before = previewLines(hunk.baselineText).map { "- $it" }
        val after = previewLines(hunk.currentText).map { "+ $it" }
        return (before + after).take(4).joinToString("\n")
    }

    private fun previewLines(text: String): List<String> {
        if (text.isEmpty()) {
            return emptyList()
        }
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val parts = normalized.split('\n')
        val lines = if (parts.size > 1 && parts.last().isEmpty()) parts.dropLast(1) else parts
        return lines.take(2)
    }

    private fun fileRow(change: FileChange): String {
        val pending = change.hunks.size
        val total = pending + change.reviewedHunks
        val hunks = if (total == 1) "1 hunk" else "$total hunks"
        return change.displayLabel(project.basePath) + "  $hunks, $pending pending"
    }

    private fun styleCapture(state: CaptureState) {
        val capturing = state == CaptureState.CAPTURING
        captureButton.text = if (capturing) "Stop" else "Start"
        captureButton.emphasized = !capturing
        captureButton.icon = IconLoader.getIcon(if (capturing) "/icons/stop.svg" else "/icons/start.svg", javaClass)
        captureButton.toolTipText = if (capturing) "Stop capture" else "Start capture"
    }

    private fun renderEmpty(state: CaptureState, noChanges: Boolean) {
        val empty = changeList.emptyText
        empty.clear()
        if (!noChanges) {
            empty.text = "No file changes"
            return
        }
        if (state == CaptureState.IDLE) {
            empty.appendLine(
                IconLoader.getIcon("/icons/empty.svg", javaClass),
                "Nothing to review",
                SimpleTextAttributes.REGULAR_ATTRIBUTES,
                null,
            )
            empty.appendLine(
                "Start a capture, then review the edits.",
                SimpleTextAttributes.GRAYED_ATTRIBUTES,
                null,
            )
            empty.appendLine("Start capture", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { _ ->
                if (!project.isDisposed) {
                    service().startCapture()
                }
            }
        } else {
            empty.appendLine(
                IconLoader.getIcon("/icons/empty.svg", javaClass),
                "No changes yet",
                SimpleTextAttributes.REGULAR_ATTRIBUTES,
                null,
            )
            empty.appendLine(
                "Edits show up here while capture is running.",
                SimpleTextAttributes.GRAYED_ATTRIBUTES,
                null,
            )
        }
    }

    private fun showBody(empty: Boolean) {
        val second = if (empty) null else hunksSection
        if (splitter.secondComponent !== second) {
            splitter.secondComponent = second
        }
        if (!empty) {
            applyProportion(if (hunksExpanded) fileProportion(snapshot.changes.size) else 1f)
        }
        changeList.putClientProperty(HUNKS_OPEN, hunksExpanded && !empty)
        showingEmpty = empty
        center.revalidate()
        center.repaint()
    }

    private fun fileProportion(files: Int): Float {
        val rows = files.coerceIn(1, 4)
        return (0.18f + rows * 0.08f).coerceIn(0.28f, 0.5f)
    }

    private fun styleList(list: JBList<String>) {
        val background = UIUtil.getListBackground()
        list.background = background
        list.foreground = UIUtil.getListForeground()
        list.selectionBackground = background
        list.selectionForeground = UIUtil.getListForeground()
        list.isOpaque = true
    }

    private fun showOverflow() {
        val menu = JPopupMenu()
        val diff = JMenuItem("Show diff")
        diff.isEnabled = selectedChange() != null
        diff.addActionListener { showSelectedDiff() }
        menu.add(diff)
        val open = JMenuItem("Open")
        open.isEnabled = selectedHunk() != null && selectedChange()?.let { SessionFiles.find(it.path) != null } == true
        open.addActionListener { openSelectedHunk() }
        menu.add(open)
        menu.addSeparator()
        val id = snapshot.sessionId
        val details = JMenuItem(if (id.isNullOrEmpty()) "No session" else "Session ${id.take(8)}")
        details.isEnabled = false
        details.toolTipText = sessionLabel.text
        menu.add(details)
        menu.show(moreButton, 0, moreButton.height)
    }

    private fun installHover(list: JBList<String>, file: Boolean) {
        list.addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseMoved(event: MouseEvent) {
                val index = list.locationToIndex(event.point)
                val bounds = if (index >= 0) list.getCellBounds(index, index) else null
                val next = if (bounds != null && bounds.contains(event.point)) index else -1
                if (list.getClientProperty(HOVER_INDEX) != next) {
                    list.putClientProperty(HOVER_INDEX, next)
                    list.repaint()
                }
            }
        })
        list.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                if (!file || event.button != MouseEvent.BUTTON1) {
                    return
                }
                val index = list.locationToIndex(event.point)
                filePressWasSelected = index >= 0 && index == list.selectedIndex
            }

            override fun mouseExited(event: MouseEvent) {
                if (list.getClientProperty(HOVER_INDEX) != -1) {
                    list.putClientProperty(HOVER_INDEX, -1)
                    list.repaint()
                }
            }

            override fun mouseClicked(event: MouseEvent) {
                if (event.button != MouseEvent.BUTTON1) {
                    return
                }
                val index = list.locationToIndex(event.point)
                if (index < 0) {
                    return
                }
                val bounds = list.getCellBounds(index, index) ?: return
                if (!bounds.contains(event.point)) {
                    return
                }
                val includeDiff = file
                val actionable = if (file) fileActions(index) else hunkActions(index)
                if (actionable) {
                    val hit = RowChrome.hit(
                        bounds.width,
                        bounds.height,
                        includeDiff,
                        event.x - bounds.x,
                        event.y - bounds.y,
                    )
                    if (hit != null) {
                        if (file) performFile(index, hit) else performHunk(index, hit)
                        return
                    }
                }
                if (file && event.clickCount == 1 && filePressWasSelected && index == list.selectedIndex) {
                    hunksExpanded = !hunksExpanded
                    applyProportion(if (hunksExpanded) fileProportion(snapshot.changes.size) else 1f)
                    list.putClientProperty(HUNKS_OPEN, hunksExpanded)
                    list.repaint()
                    return
                }
                if (event.clickCount == 2) {
                    if (file) {
                        openListedChange(index)
                    } else {
                        selectedHunkId = hunkIds.getOrNull(index)
                        openSelectedHunk()
                    }
                }
            }
        })
    }

    private fun fileActions(index: Int): Boolean {
        val row = listModel.getElementAt(index)
        val pending = FileChangeRenderer.parse(row).badge.substringBefore('/').toIntOrNull() ?: 0
        return pending > 0
    }

    private fun hunkActions(index: Int): Boolean {
        val row = hunkModel.getElementAt(index)
        return row.split("  ").getOrNull(2) == HunkStatus.PENDING.name
    }

    private fun performFile(index: Int, action: RowAction) {
        val change = snapshot.changes.getOrNull(index) ?: return
        when (action) {
            RowAction.ACCEPT -> service().acceptFile(change.path)
            RowAction.REJECT -> service().rejectFile(change.path)
            RowAction.DIFF -> ReviewDiff.show(project, change)
        }
    }

    private fun performHunk(index: Int, action: RowAction) {
        val path = selectedPath ?: return
        val hunkId = hunkIds.getOrNull(index) ?: return
        when (action) {
            RowAction.ACCEPT -> service().acceptHunk(path, hunkId)
            RowAction.REJECT -> service().rejectHunk(path, hunkId)
            RowAction.DIFF -> selectedChange()?.let { ReviewDiff.show(project, it) }
        }
    }

    private fun sectionTitle(title: String): JBLabel {
        return JBLabel(title).apply {
            foreground = ReviewColors.mutedText
            font = UIUtil.getLabelFont().deriveFont(UIUtil.getLabelFont().size2D - 1f)
            border = JBUI.Borders.empty(6, 8, 2, 8)
            horizontalAlignment = SwingConstants.LEFT
        }
    }

    private fun scroll(list: JBList<String>): JBScrollPane {
        return JBScrollPane(list).apply {
            border = JBUI.Borders.empty()
            viewport.background = UIUtil.getListBackground()
        }
    }

    private fun applyProportion(proportion: Float) {
        splitTarget = proportion
        if (!MotionGate.active(project) || abs(splitter.proportion - proportion) < 0.01f) {
            splitter.proportion = proportion
            return
        }
        kickChrome()
    }

    private fun kickChrome() {
        if (!chromeTimer.isRunning) {
            chromeTimer.start()
        }
    }

    private fun onChromeTick() {
        if (disposed || project.isDisposed) {
            chromeTimer.stop()
            return
        }
        val delta = barTarget - barValue
        if (delta != 0) {
            val step = maxOf(8, abs(delta) / 6)
            barValue = if (abs(delta) <= step) barTarget else barValue + step * delta.sign()
            progressBar.fraction = Motion.spring(barValue / 1000f)
            progressBar.repaint()
        }
        var fading = false
        for ((id, value) in fade) {
            val target = fadeTarget[id] ?: value
            if (abs(value - target) > 0.02f) {
                fade[id] = Motion.mix(value, target, 0.35f)
                fading = true
            } else if (value != target) {
                fade[id] = target
                fading = true
            }
        }
        if (fading) {
            val alphas = hunkIds.map { id -> fade[id] ?: 1f }
            publishAlphas(alphas)
        }
        val pulsing = snapshot.state == CaptureState.CAPTURING && MotionGate.active(project)
        if (pulsing) {
            captureDot.phase = CaptureDot.pulse(System.currentTimeMillis())
            captureDot.repaint()
        }
        val splitDelta = splitTarget - splitter.proportion
        val splitting = abs(splitDelta) > 0.008f
        if (splitting) {
            splitter.proportion = Motion.mix(splitter.proportion, splitTarget, 0.35f)
        } else if (splitter.proportion != splitTarget) {
            splitter.proportion = splitTarget
        }
        if (delta == 0 && !pulsing && !fading && !splitting) {
            chromeTimer.stop()
        }
    }

    private fun Int.sign(): Int = when {
        this > 0 -> 1
        this < 0 -> -1
        else -> 0
    }

    private fun emptySnapshot(): SessionSnapshot {
        return project.service<ReviewSessionService>().snapshot()
    }

    companion object {
        private val log = logger<ReviewToolWindowPanel>()
    }
}
