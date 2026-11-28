package dev.local.aichangereviewer.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.local.aichangereviewer.actions.ReviewActionIds
import dev.local.aichangereviewer.editor.EditorReviewHost
import dev.local.aichangereviewer.editor.Motion
import dev.local.aichangereviewer.editor.MotionGate
import dev.local.aichangereviewer.editor.ReviewColors
import dev.local.aichangereviewer.editor.ReviewDiff
import dev.local.aichangereviewer.editor.ReviewOperations
import dev.local.aichangereviewer.editor.ReviewTheme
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
import java.awt.Cursor
import java.awt.Dimension
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.event.ActionEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import javax.swing.AbstractAction
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel
import javax.swing.Timer
import kotlin.math.abs

/**
 * Native tool-window body: flat IDE header with capture status, progress, and
 * icon toolbar; optional external-turn strip; and a tree-accordion of changed
 * files and their pending hunks.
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
    private val statusPill = StatusPill()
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
    private val headerGroup = DefaultActionGroup()
    private val headerToolbar = ActionManager.getInstance().createActionToolbar(
        ReviewActionIds.TOOLBAR_PLACE,
        headerGroup,
        true,
    )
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
        get() = headerToolbar.component

    init {
        border = JBUI.Borders.empty()
        background = UIUtil.getListBackground()
        isOpaque = true
        preferredSize = JBUI.size(380, 520)

        accordion.visibleRowCount = 8
        accordion.selectionMode = ListSelectionModel.SINGLE_SELECTION
        accordion.cellRenderer = AccordionRenderer(project)
        accordion.fixedCellHeight = -1
        styleList(accordion)
        chromeTimer.isRepeats = true

        captureStateLabel.font = ReviewTheme.meta()
        captureDot.preferredSize = Dimension(JBUI.scale(8), JBUI.scale(8))
        statusPill.add(captureDot)
        statusPill.add(captureStateLabel)

        visualProgress.foreground = ReviewColors.secondaryText
        visualProgress.font = ReviewTheme.meta()

        headerGroup.add(iconAction("Previous change", "Previous change (Alt+Page Up)", AllIcons.Actions.PreviousOccurence, { sessionPending() }) {
            ReviewOperations.previous(project)
        })
        headerGroup.add(iconAction("Next change", "Next change (Alt+Page Down)", AllIcons.Actions.NextOccurence, { sessionPending() }) {
            ReviewOperations.next(project)
        })
        headerGroup.addSeparator()
        headerGroup.add(iconAction("Accept all", "Accept all pending changes", AllIcons.Actions.Checked, { sessionPending() }) {
            service().acceptSession()
        })
        headerGroup.add(iconAction("Reject all", "Reject all pending changes", AllIcons.Actions.Rollback, { sessionPending() }) {
            service().rejectSession()
        })
        headerGroup.addSeparator()
        headerGroup.add(CaptureToggleAction())
        headerGroup.add(MoreAction())
        headerToolbar.targetComponent = this
        headerToolbar.isReservePlaceAutoPopupIcon = false
        headerToolbar.component.isOpaque = false

        val headerRow = JBPanel<JBPanel<*>>(GridBagLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(6, 12, 6, 8)
        }
        headerRow.add(
            statusPill,
            GridBagConstraints().apply {
                gridx = 0
                gridy = 0
                anchor = GridBagConstraints.WEST
                insets = JBUI.insetsRight(8)
            },
        )
        headerRow.add(
            visualProgress,
            GridBagConstraints().apply {
                gridx = 1
                gridy = 0
                weightx = 1.0
                fill = GridBagConstraints.HORIZONTAL
                anchor = GridBagConstraints.WEST
                insets = JBUI.insetsRight(4)
            },
        )
        headerRow.add(
            headerToolbar.component,
            GridBagConstraints().apply {
                gridx = 2
                gridy = 0
                anchor = GridBagConstraints.EAST
            },
        )

        turnsLabel.foreground = ReviewColors.mutedText
        turnsLabel.font = ReviewTheme.meta()
        turnsLabel.border = JBUI.Borders.empty(0, 12, 6, 12)
        turnsLabel.isVisible = false

        val headerStack = JBPanel<JBPanel<*>>().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            headerRow.alignmentX = LEFT_ALIGNMENT
            turnsLabel.alignmentX = LEFT_ALIGNMENT
            add(headerRow)
            add(turnsLabel)
        }

        val header = HeaderBar()
        header.add(headerStack, BorderLayout.CENTER)
        header.add(progressBar, BorderLayout.SOUTH)

        center.isOpaque = false
        center.border = JBUI.Borders.empty(4, 0, 4, 0)
        center.add(scroll(accordion), BorderLayout.CENTER)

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
        bindRowKeys()
        getAccessibleContext().accessibleName = "AI Change Reviewer"
        accordion.getAccessibleContext().accessibleName = "Changed files"
        accordion.getAccessibleContext().accessibleDescription =
            "Select a file. Alt+Shift+Y accepts it and Alt+Shift+N rejects it."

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
            val capturing = snapshot.state == CaptureState.CAPTURING
            projectNameLabel.text = "Project: ${project.name}"
            captureStateLabel.text = snapshot.state.label()
            captureStateLabel.foreground = if (capturing) ReviewColors.captureChipText else ReviewColors.secondaryText
            statusPill.capturing = capturing
            sessionLabel.text = "Session: ${snapshot.sessionId ?: "(none)"}"
            changeCountLabel.text = "Changes: ${snapshot.changes.size}"
            progressLabel.text = snapshot.progress.label()
            val turn = turnsLine(snapshot.sessionId)
            turnsLabel.text = turn
            turnsLabel.isVisible = turn.isNotEmpty()
            val reviewed = snapshot.progress.reviewed
            val total = snapshot.progress.total
            visualProgress.text = when {
                total == 0 -> ""
                else -> "$reviewed/$total reviewed"
            }
            val tip = listOf(sessionLabel.text, turn).filter { it.isNotEmpty() }.joinToString(" · ")
            visualProgress.toolTipText = tip
            statusPill.toolTipText = tip
            captureDot.active = capturing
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
            headerToolbar.updateActionsAsync()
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

    private fun sessionPending(): Boolean = snapshot.changes.any { it.hunks.isNotEmpty() }

    internal fun acceptListedFile(index: Int) {
        performFile(index, RowAction.ACCEPT)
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
                "Start capture before running an external agent",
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
                "Watching for changes",
                SimpleTextAttributes.REGULAR_ATTRIBUTES,
                null,
            )
            empty.appendLine(
                "Edits appear here while capture is active",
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

    private fun iconAction(
        title: String,
        description: String,
        icon: Icon,
        enabled: () -> Boolean,
        perform: () -> Unit,
    ): AnAction {
        return object : AnAction(title, description, icon), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun update(event: AnActionEvent) {
                event.presentation.isEnabled = enabled()
            }

            override fun actionPerformed(event: AnActionEvent) {
                perform()
            }
        }
    }

    private inner class CaptureToggleAction :
        AnAction("Start capture", "Start or stop capture", AllIcons.Actions.Execute),
        DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(event: AnActionEvent) {
            val capturing = snapshot.state == CaptureState.CAPTURING
            event.presentation.icon = if (capturing) AllIcons.Actions.Suspend else AllIcons.Actions.Execute
            event.presentation.text = if (capturing) "Stop capture" else "Start capture"
            event.presentation.description = event.presentation.text
        }

        override fun actionPerformed(event: AnActionEvent) {
            toggleCapture()
        }
    }

    private inner class MoreAction :
        AnAction("More", "More actions", AllIcons.Actions.More),
        DumbAware {
        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun actionPerformed(event: AnActionEvent) {
            val menu = DefaultActionGroup()
            menu.add(iconAction("Accept file", "Accept every pending hunk in the selected file", AllIcons.Actions.Checked, { selectedOrFirstPath() != null }) {
                val path = selectedOrFirstPath() ?: return@iconAction
                service().acceptFile(path)
            })
            menu.add(iconAction("Reject file", "Reject every pending hunk in the selected file", AllIcons.Actions.Rollback, { selectedOrFirstPath() != null }) {
                val path = selectedOrFirstPath() ?: return@iconAction
                service().rejectFile(path)
            })
            menu.addSeparator()
            menu.add(iconAction("Show diff", "Show the diff for the selected file", AllIcons.Actions.Diff, { selectedChange() != null }) {
                showSelectedDiff()
            })
            menu.add(iconAction("Open", "Open the selected hunk", AllIcons.Actions.Edit, {
                selectedHunk() != null && selectedChange()?.let { SessionFiles.find(it.path) != null } == true
            }) {
                openSelectedHunk()
            })
            val popup = ActionManager.getInstance().createActionPopupMenu(ReviewActionIds.TOOLBAR_PLACE, menu)
            popup.component.show(headerToolbar.component, 0, headerToolbar.component.height)
        }
    }

    private fun bindRowKeys() {
        val input = accordion.getInputMap(JComponent.WHEN_FOCUSED)
        input.put(
            KeyStroke.getKeyStroke(KeyEvent.VK_Y, InputEvent.ALT_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK),
            "review.acceptRow",
        )
        input.put(
            KeyStroke.getKeyStroke(KeyEvent.VK_N, InputEvent.ALT_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK),
            "review.rejectRow",
        )
        accordion.actionMap.put("review.acceptRow", rowKeyAction(RowAction.ACCEPT))
        accordion.actionMap.put("review.rejectRow", rowKeyAction(RowAction.REJECT))
    }

    private fun rowKeyAction(action: RowAction): AbstractAction {
        return object : AbstractAction() {
            override fun actionPerformed(event: ActionEvent) {
                val index = accordion.selectedIndex
                if (index < 0 || index >= accordionModel.size()) {
                    return
                }
                val row = accordionModel.getElementAt(index)
                if (row.hunkIndex < 0 && row.fileIndex >= 0) {
                    performFile(row.fileIndex, action)
                } else if (row.hunkIndex >= 0) {
                    performHunk(row.hunkIndex, action)
                }
            }
        }
    }

    private fun installHover() {
        accordion.addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseMoved(event: MouseEvent) {
                val index = accordion.locationToIndex(event.point)
                val bounds = if (index >= 0) accordion.getCellBounds(index, index) else null
                val next = if (bounds != null && bounds.contains(event.point)) index else -1
                var actionHit: RowAction? = null
                var tip: String? = null
                if (next >= 0 && next < accordionModel.size() && bounds != null) {
                    val row = accordionModel.getElementAt(next)
                    val file = row.hunkIndex < 0 && row.fileIndex >= 0
                    val localX = event.x - bounds.x
                    val localY = event.y - bounds.y
                    if (file && fileActions(row)) {
                        actionHit = RowChrome.hit(bounds.width, bounds.height, true, localX, localY)
                        tip = when (actionHit) {
                            RowAction.ACCEPT -> "Accept file"
                            RowAction.REJECT -> "Reject file"
                            RowAction.DIFF -> "Show diff"
                            null -> null
                        }
                    } else if (!file && row.hunkIndex >= 0 && hunkActions(row)) {
                        actionHit = RowChrome.hitCorner(bounds.width, localX, localY)
                        tip = when (actionHit) {
                            RowAction.ACCEPT -> "Accept hunk"
                            RowAction.REJECT -> "Reject hunk"
                            RowAction.DIFF -> "Show diff"
                            null -> null
                        }
                    }
                }
                val indexChanged = accordion.getClientProperty(HOVER_INDEX) != next
                val actionChanged = accordion.getClientProperty(HOVER_ACTION) != actionHit
                if (indexChanged || actionChanged) {
                    accordion.putClientProperty(HOVER_INDEX, next)
                    accordion.putClientProperty(HOVER_ACTION, actionHit)
                    accordion.cursor = if (actionHit != null) {
                        Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    } else {
                        Cursor.getDefaultCursor()
                    }
                    accordion.toolTipText = tip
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
                val changed = accordion.getClientProperty(HOVER_INDEX) != -1 ||
                    accordion.getClientProperty(HOVER_ACTION) != null
                if (changed) {
                    accordion.putClientProperty(HOVER_INDEX, -1)
                    accordion.putClientProperty(HOVER_ACTION, null)
                    accordion.cursor = Cursor.getDefaultCursor()
                    accordion.toolTipText = null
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
