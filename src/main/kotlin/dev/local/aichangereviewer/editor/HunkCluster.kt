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
        if (active == null || editor.isDisposed) {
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
     * Preferred height must stay 0. [EditorImpl.PanelWithFloatingToolbar.doLayout]
     * subtracts a non-custom child's preferred height from the vertical scrollbar
     * and then a later 0-height child resets the scrollbar's y, so the next pass
     * subtracts again. The custom-layer marker stretches this overlay instead.
     */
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
            val pillHeight = JBUI.scale(18)
            active.renderer.paintChips(editor, canvas, cluster.x, cluster.y, pillHeight)
        } finally {
            canvas.dispose()
        }
    }

    private fun boundsFor(active: ControlMark): PlacedCluster? {
        val content = editor.contentComponent
        val offset = active.offset.coerceIn(0, editor.document.textLength)
        val xy = editor.visualPositionToXY(editor.offsetToVisualPosition(offset))
        val boxes = active.renderer.layout(editor)
        val last = boxes.lastOrNull() ?: return null
        val clusterWidth = ClusterPlacement.clusterWidth(boxes)
        val pad = JBUI.scale(8)
        val lineX = xy.x
        val usableRight = ClusterPlacement.usableRight(editor)
        val placed = decorations.controlInlayBounds(active.renderer)
        if (placed != null && placed.width > JBUI.scale(8) && content.isShowing && isShowing) {
            val inOverlay = SwingUtilities.convertPoint(content, xy, this)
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
            if (!content.isShowing || !isShowing) {
                return null
            }
            val inOverlay = SwingUtilities.convertPoint(content, xy, this)
            val y = inOverlay.y + (editor.lineHeight - pillHeight) / 2
            val painted = last.x + last.width
            return PlacedCluster(Rectangle(inOverlay.x + JBUI.scale(4), y, painted, pillHeight), overflow = false)
        }
        // The block row paints both pills. The overlay stays hidden so the
        // two copies cannot stack, and a 0×0 overlay cannot hide them.
        active.renderer.paintedByOverlay = false
        decorations.showOverflow(active.renderer)
        return null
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
     * Without it, doLayout shrinks the overlay to its preferred size. A 0×0
     * preferred size then fights any later setBounds and the component flickers.
     */
    internal fun markFullEditorLayer(overlay: JComponent) {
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
