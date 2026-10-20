package dev.local.aichangereviewer.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.VisibleAreaEvent
import com.intellij.openapi.editor.event.VisibleAreaListener
import com.intellij.util.ui.JBUI
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JLayeredPane
import javax.swing.SwingUtilities

/**
 * Paints the Accept / Reject cluster for the focused hunk.
 *
 * An after-line-end inlay is placed after the code. On a narrow editor that
 * runs past the visible edge and the platform clips it. This overlay keeps
 * both pills inside the visible area, just after the code when they fit and
 * against the right edge when they do not.
 */
internal class HunkClusterOverlay(
    private val editor: Editor,
    private val decorations: EditorDecorations,
) : JComponent() {
    private var mark: ControlMark? = null
    private val cluster = Rectangle()

    init {
        isOpaque = false
        isFocusable = false
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) {
                val active = mark ?: return
                val control = active.renderer.controlAt(editor, event.x - cluster.x) ?: return
                decorations.press(active.renderer, control)
                active.renderer.perform(editor.project ?: return, control)
                event.consume()
            }

            override fun mouseExited(event: MouseEvent) {
                val active = mark ?: return
                decorations.hover(null, null)
                toolTipText = null
                decorations.repaintCluster(active.renderer)
            }
        })
        addMouseMotionListener(object : MouseAdapter() {
            override fun mouseMoved(event: MouseEvent) {
                val active = mark ?: return
                val control = active.renderer.controlAt(editor, event.x - cluster.x)
                decorations.hover(active.renderer, control)
                toolTipText = control?.let { active.renderer.tooltip(it) }
            }
        })
    }

    fun follow(next: ControlMark?) {
        val previous = mark
        if (previous != null && previous !== next) {
            previous.renderer.paintedByOverlay = false
        }
        mark = next
        if (next == null) {
            isVisible = false
            return
        }
        place()
    }

    fun place() {
        val active = mark
        if (active == null || editor.isDisposed || width <= 0) {
            isVisible = false
            return
        }
        val placed = boundsFor(active) ?: run {
            active.renderer.paintedByOverlay = false
            isVisible = false
            return
        }
        val overflow = placed.clamped
        active.renderer.paintedByOverlay = overflow
        cluster.setBounds(placed.bounds)
        isVisible = overflow
        if (overflow) {
            repaint()
        }
    }

    override fun getPreferredSize(): Dimension = Dimension(0, 0)

    override fun getMinimumSize(): Dimension = Dimension(0, 0)

    override fun contains(x: Int, y: Int): Boolean {
        return isVisible && cluster.contains(x, y)
    }

    override fun paintComponent(graphics: Graphics) {
        val active = mark ?: return
        if (!isVisible) {
            return
        }
        val canvas = graphics.create() as Graphics2D
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            canvas.font = ReviewControlsRenderer.buttonFont(editor)
            val metrics = canvas.fontMetrics
            val boxes = active.renderer.layout(editor)
            val pillHeight = JBUI.scale(22)
            val y = cluster.y
            val arc = pillHeight
            val now = System.currentTimeMillis()
            for ((control, label) in ReviewControlsRenderer.LABELS) {
                val box = boxes.first { it.control == control }
                val hoverAmount = active.renderer.hover.amount(control, now)
                val pressed = active.renderer.hover.isPressed(control)
                val x = cluster.x + box.x
                canvas.color = ReviewColors.pillFill(control, hoverAmount, pressed)
                canvas.fillRoundRect(x, y, box.width, pillHeight, arc, arc)
                canvas.color = ReviewColors.pillBorder
                canvas.drawRoundRect(x, y, box.width - 1, pillHeight - 1, arc, arc)
                canvas.color = ReviewColors.pillText(control, hoverAmount)
                val textX = x + (box.width - metrics.stringWidth(label)) / 2
                val textY = y + (pillHeight - metrics.height) / 2 + metrics.ascent
                canvas.drawString(label, textX, textY)
            }
        } finally {
            canvas.dispose()
        }
    }

    private fun boundsFor(active: ControlMark): PlacedCluster? {
        val content = editor.contentComponent
        if (!content.isShowing || !isShowing) {
            return null
        }
        val offset = active.offset.coerceIn(0, editor.document.textLength)
        val xy = editor.visualPositionToXY(editor.offsetToVisualPosition(offset))
        val inOverlay = SwingUtilities.convertPoint(content, xy, this)
        val boxes = active.renderer.layout(editor)
        val last = boxes.lastOrNull() ?: return null
        val clusterWidth = last.x + last.width
        val visible = editor.scrollingModel.visibleArea
        val visibleInOverlay = SwingUtilities.convertRectangle(content, visible, this)
        val pad = JBUI.scale(8)
        val naturalX = inOverlay.x + pad
        val origin = ClusterPlacement.origin(
            naturalX = naturalX,
            clusterWidth = clusterWidth,
            visibleLeft = visibleInOverlay.x,
            visibleRight = visibleInOverlay.x + visibleInOverlay.width,
            pad = pad,
        )
        val pillHeight = JBUI.scale(22)
        val y = inOverlay.y + (editor.lineHeight - pillHeight) / 2
        val clamped = origin < naturalX - 1
        return PlacedCluster(Rectangle(origin, y, clusterWidth, pillHeight), clamped)
    }

    private data class PlacedCluster(val bounds: Rectangle, val clamped: Boolean)
}

internal object HunkClusterHost {
    private const val RESIZED: String = "ai.change.reviewer.cluster.resized"

    fun install(editor: Editor, decorations: EditorDecorations): HunkClusterOverlay {
        val overlay = HunkClusterOverlay(editor, decorations)
        val layered = editorLayer(editor.component)
        if (layered != null) {
            layered.setLayer(overlay, JLayeredPane.PALETTE_LAYER)
            layered.add(overlay)
            overlay.setBounds(0, 0, layered.width, layered.height)
        }
        val visible = VisibleAreaListener { _: VisibleAreaEvent ->
            val host = overlay.parent ?: return@VisibleAreaListener
            overlay.setBounds(0, 0, host.width, host.height)
            overlay.place()
        }
        val resized = object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) {
                val host = overlay.parent ?: return
                overlay.setBounds(0, 0, host.width, host.height)
                overlay.place()
            }
        }
        editor.scrollingModel.addVisibleAreaListener(visible, decorations)
        editor.component.addComponentListener(resized)
        overlay.putClientProperty(RESIZED, resized)
        return overlay
    }

    fun detach(editor: Editor, overlay: HunkClusterOverlay) {
        overlay.follow(null)
        val resized = overlay.getClientProperty(RESIZED) as? ComponentAdapter
        if (!editor.isDisposed && resized != null) {
            editor.component.removeComponentListener(resized)
        }
        val parent = overlay.parent
        parent?.remove(overlay)
        parent?.repaint()
    }

    private fun editorLayer(component: java.awt.Component): JLayeredPane? {
        if (component is JLayeredPane) {
            return component
        }
        val pending = ArrayDeque<java.awt.Component>()
        pending.add(component)
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (current is JLayeredPane) {
                return current
            }
            if (current is java.awt.Container) {
                for (child in current.components) {
                    pending.add(child)
                }
            }
        }
        return SwingUtilities.getAncestorOfClass(JLayeredPane::class.java, component) as? JLayeredPane
    }
}
