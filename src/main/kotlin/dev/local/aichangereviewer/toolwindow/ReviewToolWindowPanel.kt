package dev.local.aichangereviewer.toolwindow

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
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
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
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
    private var chevron = 1f
    private var chevronTarget = 1f
    private var filePressWasSelected = false
    private val fileRowTexts = ArrayList<String>()
    private val hunkRowTexts = ArrayList<String>()
    private val hunkIds = ArrayList<String>()
    private val accordionModel = DefaultListModel<AccordionRow>()
    private val accordion = JBList(accordionModel)
    private val previousButton = PillButton("Previous", emphasized = false)
    private val nextButton = PillButton("Next", emphasized = false)
    private val acceptFileButton = PillButton("Accept file", emphasized = true)
    private val rejectFileButton = PillButton("Reject file", emphasized = false)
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
        get() = fileRowTexts.toList()

    internal val hunkRows: List<String>
        get() = hunkRowTexts.toList()

    internal val reviewActions: JComponent
        get() = reviewActionPanel

    init {
        border = JBUI.Borders.empty(8, 8, 6, 8)
        background = UIUtil.getPanelBackground()
        isOpaque = true
        preferredSize = JBUI.size(420, 520)

        accordion.visibleRowCount = 8
        accordion.selectionMode = ListSelectionModel.SINGLE_SELECTION
        accordion.cellRenderer = AccordionRenderer(project)
        accordion.fixedCellHeight = -1
        styleList(accordion)
        chromeTimer.isRepeats = true

        captureStateLabel.font = dev.local.aichangereviewer.editor.ReviewTheme.meta()
        captureDot.preferredSize = java.awt.Dimension(JBUI.scale(8), JBUI.scale(8))
        statusChip.add(captureDot)
        statusChip.add(captureStateLabel)
        captureButton.addActionListener { toggleCapture() }
        visualProgress.foreground = ReviewColors.captionText
        visualProgress.font = dev.local.aichangereviewer.editor.ReviewTheme.semibold()
        val headerRow = JBPanel<JBPanel<*>>(GridBagLayout()).apply { isOpaque = false }
        val chipConstraints = GridBagConstraints().apply {
            gridx = 0
            gridy = 0
            anchor = GridBagConstraints.CENTER
            insets = JBUI.insetsRight(8)
        }
        val progressConstraints = GridBagConstraints().apply {
            gridx = 1
            gridy = 0
            weightx = 1.0
            fill = GridBagConstraints.HORIZONTAL
            anchor = GridBagConstraints.CENTER
            insets = JBUI.insetsRight(8)
        }
        val stopConstraints = GridBagConstraints().apply {
            gridx = 2
            gridy = 0
            anchor = GridBagConstraints.CENTER
        }
        headerRow.add(statusChip, chipConstraints)
        headerRow.add(visualProgress, progressConstraints)
        headerRow.add(captureButton, stopConstraints)
        turnsLabel.foreground = ReviewColors.mutedText
        turnsLabel.font = dev.local.aichangereviewer.editor.ReviewTheme.meta()
        turnsLabel.border = JBUI.Borders.emptyTop(2)
        progressBar.alignmentX = LEFT_ALIGNMENT
        val headerBody = JBPanel<JBPanel<*>>().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            add(headerRow)
            add(Box.createVerticalStrut(JBUI.scale(4)))
            add(progressBar)
            add(turnsLabel)
        }
        headerRow.alignmentX = LEFT_ALIGNMENT
        headerRow.maximumSize = java.awt.Dimension(Int.MAX_VALUE, JBUI.scale(32))
        progressBar.maximumSize = java.awt.Dimension(Int.MAX_VALUE, JBUI.scale(6))
        turnsLabel.alignmentX = LEFT_ALIGNMENT
        val header = HeaderCard()
        header.add(headerBody, BorderLayout.CENTER)
        header.add(reviewActionPanel, BorderLayout.SOUTH)

        center.isOpaque = false
        center.add(scroll(accordion), BorderLayout.CENTER)

        reviewActionPanel.isOpaque = false
        reviewActionPanel.border = JBUI.Borders.empty(8, 4, 2, 4)
        reviewActionPanel.add(previousButton)
        reviewActionPanel.add(nextButton)
        reviewActionPanel.add(acceptFileButton)
        reviewActionPanel.add(rejectFileButton)
        reviewActionPanel.add(acceptSessionButton)
        reviewActionPanel.add(rejectSessionButton)
        reviewActionPanel.add(moreButton)
        moreButton.toolTipText = "More actions"
        previousButton.toolTipText = "Previous change (Alt+Page Up)"
        nextButton.toolTipText = "Next change (Alt+Page Down)"
        previousButton.addActionListener { dev.local.aichangereviewer.editor.ReviewOperations.previous(project) }
        nextButton.addActionListener { dev.local.aichangereviewer.editor.ReviewOperations.next(project) }
        acceptFileButton.addActionListener {
            val path = selectedOrFirstPath() ?: return@addActionListener
            service().acceptFile(path)
        }
        rejectFileButton.addActionListener {
            val path = selectedOrFirstPath() ?: return@addActionListener
            service().rejectFile(path)
        }
        acceptSessionButton.addActionListener { service().acceptSession() }
        rejectSessionButton.addActionListener { service().rejectSession() }
        moreButton.addActionListener { showOverflow() }

        add(header, BorderLayout.NORTH)
        add(center, BorderLayout.CENTER)
        project.service<EditorReviewHost>()

        accordion.addListSelectionListener { event ->
            if (rendering || event.valueIsAdjusting) {
                return@addListSelectionListener
            }
            val index = accordion.selectedIndex
            if (index < 0 || index >= accordionModel.size()) {
                return@addListSelectionListener
            }
            val row = accordionModel.getElementAt(index)
            if (row.hunkIndex >= 0) {
                selectedHunkId = hunkIds.getOrNull(row.hunkIndex)
                return@addListSelectionListener
            }
            val path = snapshot.changes.getOrNull(row.fileIndex)?.path
            if (path != null && path != selectedPath) {
                selectedPath = path
                selectedHunkId = null
                hunksExpanded = true
                rebuildAccordion()
            }
        }
        installHover()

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

    private fun selectedOrFirstPath(): String? {
        selectedChange()?.path?.let { return it }
        return snapshot.changes.firstOrNull { it.hunks.isNotEmpty() }?.path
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
            fileRowTexts.clear()
            for (change in snapshot.changes) {
                fileRowTexts.add(fileRow(change))
            }
            for (skipped in snapshot.skipped) {
                fileRowTexts.add(skippedRow(skipped))
            }
            val index = snapshot.changes.indexOfFirst { it.path == selectedPath }
            val select = when {
                index >= 0 -> index
                snapshot.changes.isNotEmpty() -> 0
                else -> -1
            }
            selectedPath = if (select >= 0) snapshot.changes[select].path else null
            if (selectedPath == null) {
                selectedHunkId = null
            }
            rebuildAccordion()
            updateFooter()
        } finally {
            rendering = false
        }
    }

    private fun rebuildAccordion() {
        val change = selectedChange()
        hunkRowTexts.clear()
        hunkIds.clear()
        val hunks = change?.hunks?.sortedWith(compareBy({ it.startOffset2 }, { it.startOffset1 }, { it.id })).orEmpty()
        val seen = HashSet<String>()
        for (hunk in hunks) {
            hunkIds.add(hunk.id)
            hunkRowTexts.add("${hunk.lineLabel()}  ${hunk.kind}  ${hunk.status}  ${hunk.preview()}\u001f${miniDiff(hunk)}")
            seen.add(hunk.id)
            fadeFor(hunk)
        }
        fade.keys.retainAll(seen)
        fadeTarget.keys.retainAll(seen)
        if (selectedHunkId != null && hunks.none { it.id == selectedHunkId }) {
            selectedHunkId = null
        }
        if (selectedHunkId == null && hunks.isNotEmpty() && hunksExpanded) {
            selectedHunkId = hunks.first().id
        }
        val expandedLabel = if (hunksExpanded && change != null) {
            FileChangeRenderer.parse(fileRow(change)).name
        } else {
            null
        }
        accordionModel.clear()
        val stats = ArrayList<String>()
        val alphas = ArrayList<Float>()
        snapshot.changes.forEachIndexed { fileIndex, file ->
            val text = fileRow(file)
            accordionModel.addElement(AccordionRow(fileIndex, -1, text))
            stats.add(diffStat(file))
            alphas.add(1f)
            if (file.path == selectedPath && hunksExpanded) {
                hunks.forEachIndexed { hunkIndex, hunk ->
                    accordionModel.addElement(AccordionRow(fileIndex, hunkIndex, hunkRowTexts[hunkIndex]))
                    stats.add("")
                    alphas.add(fade[hunk.id] ?: 1f)
                }
            }
        }
        snapshot.skipped.forEach { skipped ->
            accordionModel.addElement(AccordionRow(-1, -1, skippedRow(skipped)))
            stats.add("")
            alphas.add(1f)
        }
        accordion.putClientProperty(FILE_STATS, stats)
        accordion.putClientProperty(ROW_ALPHA, alphas)
        accordion.putClientProperty(HUNKS_OPEN, expandedLabel)
        chevronTarget = if (expandedLabel != null) 1f else 0f
        if (!MotionGate.active(project)) {
            chevron = chevronTarget
        }
        accordion.putClientProperty(CHEVRON_AMOUNT, chevron)
        if (chevron != chevronTarget) {
            kickChrome()
        }
        val select = (0 until accordionModel.size()).firstOrNull { index ->
            val row = accordionModel.getElementAt(index)
            if (selectedHunkId != null && hunksExpanded) {
                row.hunkIndex >= 0 && hunkIds.getOrNull(row.hunkIndex) == selectedHunkId
            } else {
                row.hunkIndex < 0 && snapshot.changes.getOrNull(row.fileIndex)?.path == selectedPath
            }
        } ?: -1
        rendering = true
        try {
            if (select >= 0) {
                accordion.selectedIndex = select
                accordion.ensureIndexIsVisible(select)
            } else {
                accordion.clearSelection()
            }
        } finally {
            rendering = false
        }
        accordion.repaint()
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
        accordion.putClientProperty(ROW_ALPHA, alphas)
        accordion.repaint()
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

    private fun diffStat(change: FileChange): String = change.pendingLineDeltaLabel()

    private fun miniDiff(hunk: ReviewHunk): String {
        return MiniDiff.format(hunk.kind, hunk.baselineText, hunk.currentText)
    }

    private fun fileRow(change: FileChange): String {
        val pending = change.hunks.size
        val total = pending + change.reviewedHunks
        val hunks = if (total == 1) "1 hunk" else "$total hunks"
        return change.displayLabel(project.basePath) + "  $hunks, $pending pending"
    }

    private fun styleCapture(state: CaptureState) {
        val capturing = state == CaptureState.CAPTURING
        captureButton.text = if (capturing) "" else "Start"
        captureButton.emphasized = !capturing
        captureButton.quiet = capturing
        captureButton.icon = IconLoader.getIcon(if (capturing) "/icons/stop.svg" else "/icons/start.svg", javaClass)
        captureButton.toolTipText = if (capturing) "Stop capture" else "Start capture"
        captureButton.accessibleContext.accessibleName = if (capturing) "Stop" else "Start"
    }

    private fun renderEmpty(state: CaptureState, noChanges: Boolean) {
        val empty = accordion.emptyText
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
        showingEmpty = empty
        center.revalidate()
        center.repaint()
    }

    private fun styleList(list: JBList<*>) {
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

    private fun installHover() {
        accordion.addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseMoved(event: MouseEvent) {
                val index = accordion.locationToIndex(event.point)
                val bounds = if (index >= 0) accordion.getCellBounds(index, index) else null
                val next = if (bounds != null && bounds.contains(event.point)) index else -1
                if (accordion.getClientProperty(HOVER_INDEX) != next) {
                    accordion.putClientProperty(HOVER_INDEX, next)
                    accordion.repaint()
                }
            }
        })
        accordion.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                if (event.button != MouseEvent.BUTTON1) {
                    return
                }
                val index = accordion.locationToIndex(event.point)
                val row = if (index >= 0 && index < accordionModel.size()) accordionModel.getElementAt(index) else null
                filePressWasSelected = row != null && row.hunkIndex < 0 && index == accordion.selectedIndex
            }

            override fun mouseExited(event: MouseEvent) {
                if (accordion.getClientProperty(HOVER_INDEX) != -1) {
                    accordion.putClientProperty(HOVER_INDEX, -1)
                    accordion.repaint()
                }
            }

            override fun mouseClicked(event: MouseEvent) {
                if (event.button != MouseEvent.BUTTON1) {
                    return
                }
                val index = accordion.locationToIndex(event.point)
                if (index < 0 || index >= accordionModel.size()) {
                    return
                }
                val bounds = accordion.getCellBounds(index, index) ?: return
                if (!bounds.contains(event.point)) {
                    return
                }
                val row = accordionModel.getElementAt(index)
                val file = row.hunkIndex < 0 && row.fileIndex >= 0
                val localX = event.x - bounds.x
                val localY = event.y - bounds.y
                if (file && fileActions(row)) {
                    val hit = RowChrome.hit(bounds.width, bounds.height, true, localX, localY)
                    if (hit != null) {
                        performFile(row.fileIndex, hit)
                        return
                    }
                }
                if (!file && row.hunkIndex >= 0 && hunkActions(row)) {
                    val hit = RowChrome.hitCorner(bounds.width, localX, localY)
                    if (hit != null) {
                        performHunk(row.hunkIndex, hit)
                        return
                    }
                }
                if (file && event.clickCount == 1 && filePressWasSelected && index == accordion.selectedIndex) {
                    hunksExpanded = !hunksExpanded
                    rebuildAccordion()
                    return
                }
                if (event.clickCount == 2) {
                    if (file) {
                        openListedChange(row.fileIndex)
                    } else if (row.hunkIndex >= 0) {
                        selectedHunkId = hunkIds.getOrNull(row.hunkIndex)
                        openSelectedHunk()
                    }
                }
            }
        })
    }

    private fun fileActions(row: AccordionRow): Boolean {
        val pending = FileChangeRenderer.parse(row.text).badge.substringBefore('/').toIntOrNull() ?: 0
        return pending > 0
    }

    private fun hunkActions(row: AccordionRow): Boolean {
        return row.text.substringBefore('\u001f').split("  ").getOrNull(2) == HunkStatus.PENDING.name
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

    private fun scroll(list: JBList<*>): JBScrollPane {
        return JBScrollPane(list).apply {
            border = JBUI.Borders.empty()
            viewport.background = UIUtil.getListBackground()
        }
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
            progressBar.fraction = barValue / 1000f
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
            val alphas = ArrayList<Float>(accordionModel.size())
            for (index in 0 until accordionModel.size()) {
                val row = accordionModel.getElementAt(index)
                val hunkId = hunkIds.getOrNull(row.hunkIndex)
                alphas.add(if (hunkId == null) 1f else fade[hunkId] ?: 1f)
            }
            publishAlphas(alphas)
        }
        var turning = false
        if (abs(chevron - chevronTarget) > 0.02f) {
            chevron = Motion.mix(chevron, chevronTarget, 0.45f)
            turning = true
        } else if (chevron != chevronTarget) {
            chevron = chevronTarget
            turning = true
        }
        if (turning) {
            accordion.putClientProperty(CHEVRON_AMOUNT, chevron)
            accordion.repaint()
        }
        val pulsing = snapshot.state == CaptureState.CAPTURING && MotionGate.active(project)
        if (pulsing) {
            captureDot.phase = CaptureDot.pulse(System.currentTimeMillis())
            captureDot.repaint()
        }
        if (delta == 0 && !pulsing && !fading && !turning) {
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
