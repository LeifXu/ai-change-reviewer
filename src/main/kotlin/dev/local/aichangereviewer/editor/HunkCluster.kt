package dev.local.aichangereviewer.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.VisibleAreaEvent
import com.intellij.openapi.util.Key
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
 * Paints the Accept / Reject cluster when it does not fit after the code.
 *
 * The after-line-end inlay draws the pills when they fit in the margin past
 * the glyphs. When they would have to slide left onto the text, this overlay
 * draws them on the empty block row under the hunk instead.
 */
internal class HunkClusterOverlay(
    private val editor: Editor,
    private val decorations: EditorDecorations,
) : JComponent() {
    private var mark: ControlMark? = null
    private val cluster = Rectangle()
    private var placing = false
    private var retryPosted = false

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
            decorations.showOverflow(null)
            return
        }
        place()
    }

    fun place() {
        if (placing) {
            return
        }
        placing = true
        try {
            placeNow()
        } finally {
            placing = false
        }
    }

    private fun placeNow() {
        val active = mark
        if (active == null || editor.isDisposed || width <= 0) {
            isVisible = false
            return
        }
        val placed = boundsFor(active) ?: run {
            if (active.renderer.inline) {
                active.renderer.paintedByOverlay = false
            }
            isVisible = false
            return
        }
        active.renderer.paintedByOverlay = placed.overflow
        cluster.setBounds(placed.bounds)
        isVisible = placed.overflow
        if (placed.overflow) {
            repaint()
        }
    }

    /**
     * The editor layered pane sizes unknown children from their preferred size
     * and pins them to the top-right. A 0×0 size removes the cluster. Reporting
     * the pane's size keeps the overlay over the whole editor; [contains] still
     * limits hits to the pills.
     */
    override fun getPreferredSize(): Dimension {
        val host = parent
        if (host != null && host.width > 0 && host.height > 0) {
            return Dimension(host.width, host.height)
        }
        return Dimension(0, 0)
    }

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
        val clusterWidth = ClusterPlacement.clusterWidth(boxes)
        val pad = JBUI.scale(8)
        val lineX = xy.x
        val usableRight = ClusterPlacement.usableRight(editor)
        val placed = decorations.controlInlayBounds(active.renderer)
        if (placed != null && placed.width > JBUI.scale(8)) {
            val placedX = SwingUtilities.convertPoint(content, placed.location, this).x
            if (placedX + 2 < inOverlay.x) {
                active.renderer.forceOverflow = true
            }
        }
        val geometryFits = ClusterPlacement.fits(lineX, clusterWidth, usableRight, pad)
        if (!geometryFits) {
            active.renderer.forceOverflow = true
        } else if (active.renderer.forceOverflow) {
            val spare = usableRight - pad - (lineX + clusterWidth)
            if (spare > JBUI.scale(24)) {
                active.renderer.forceOverflow = false
            }
        }
        val fits = geometryFits && !active.renderer.forceOverflow
        val wasInline = active.renderer.inline
        active.renderer.inline = fits
        if (wasInline != fits) {
            decorations.refreshControlWidth(active.renderer)
        }
        val pillHeight = JBUI.scale(22)
        if (fits) {
            decorations.showOverflow(null)
            val y = inOverlay.y + (editor.lineHeight - pillHeight) / 2
            val painted = last.x + last.width
            return PlacedCluster(Rectangle(inOverlay.x + JBUI.scale(4), y, painted, pillHeight), overflow = false)
        }
        active.renderer.paintedByOverlay = true
        decorations.showOverflow(active.renderer)
        val row = decorations.overflowBounds()
        if (row == null) {
            if (!retryPosted) {
                retryPosted = true
                SwingUtilities.invokeLater {
                    retryPosted = false
                    place()
                }
            }
            return null
        }
        val rowInOverlay = SwingUtilities.convertRectangle(content, row, this)
        val visible = editor.scrollingModel.visibleArea
        val visibleInOverlay = SwingUtilities.convertRectangle(content, visible, this)
        val painted = last.x + last.width
        val right = SwingUtilities.convertPoint(content, java.awt.Point(usableRight, 0), this).x
        val origin = (right - pad - painted).coerceAtLeast(visibleInOverlay.x + pad)
        val y = rowInOverlay.y + (rowInOverlay.height - pillHeight) / 2
        return PlacedCluster(Rectangle(origin, y, painted, pillHeight), overflow = true)
    }

    private data class PlacedCluster(val bounds: Rectangle, val overflow: Boolean)
}

internal object HunkClusterHost {
    private const val RESIZED: String = "ai.change.reviewer.cluster.resized"
    private val OVERLAY: Key<HunkClusterOverlay> = Key.create("ai.change.reviewer.clusterOverlay")

    fun install(editor: Editor, decorations: EditorDecorations): HunkClusterOverlay {
        val overlay = HunkClusterOverlay(editor, decorations)
        editor.putUserData(OVERLAY, overlay)
        val layered = editorLayer(editor.component)
        if (layered != null) {
            markFullEditorLayer(overlay)
            layered.setLayer(overlay, JLayeredPane.PALETTE_LAYER)
            layered.add(overlay)
            overlay.setBounds(0, 0, layered.width, layered.height)
            layered.revalidate()
            SwingUtilities.invokeLater { overlay.place() }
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

    fun reflow(editor: Editor) {
        editor.getUserData(OVERLAY)?.place()
    }

    fun detach(editor: Editor, overlay: HunkClusterOverlay) {
        editor.putUserData(OVERLAY, null)
        overlay.follow(null)
        val resized = overlay.getClientProperty(RESIZED) as? ComponentAdapter
        if (!editor.isDisposed && resized != null) {
            editor.component.removeComponentListener(resized)
        }
        val parent = overlay.parent
        parent?.remove(overlay)
        parent?.repaint()
    }

    /**
     * EditorImpl stretches children that carry this private marker to the pane.
     * Without it, doLayout shrinks the overlay to its old 0×0 preferred size.
     */
    private fun markFullEditorLayer(overlay: JComponent) {
        val marker = runCatching {
            Class.forName("com.intellij.openapi.editor.impl.EditorImpl")
                .getDeclaredField("CUSTOM_LAYER_MARKER")
                .apply { isAccessible = true }
                .get(null)
        }.getOrNull() ?: return
        overlay.putClientProperty(marker, java.lang.Boolean.TRUE)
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
