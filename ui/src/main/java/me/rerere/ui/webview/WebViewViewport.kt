package me.rerere.ui.webview

import android.graphics.Rect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.UnplacedAwareModifierNode
import kotlin.math.ceil
import kotlin.math.floor

internal class WebViewViewport {
    var layer: ViewportSoftwareLayer? = null
    private var coordinates: LayoutCoordinates? = null
    private val rootToLocal = Matrix()

    val modifier: Modifier = ViewportElement(this)

    fun clip(bounds: Rect) {
        val coordinates = coordinates
        if (coordinates == null || !coordinates.isAttached) {
            bounds.setEmpty()
            return
        }

        val root = coordinates.findRootCoordinates()
        val rect = root.localBoundingBoxOf(coordinates, clipBounds = true)
            .intersect(0f, 0f, root.size.width.toFloat(), root.size.height.toFloat())
        if (rect.isEmpty) {
            bounds.setEmpty()
            return
        }

        coordinates.transformFrom(root, rootToLocal)
        val (left, top, right, bottom) = rootToLocal.map(rect)
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite() ||
            !bounds.intersect(floor(left).toInt(), floor(top).toInt(), ceil(right).toInt(), ceil(bottom).toInt())
        ) {
            bounds.setEmpty()
        }
    }

    private data class ViewportElement(val viewport: WebViewViewport) : ModifierNodeElement<ViewportNode>() {
        override fun create() = ViewportNode(viewport)

        override fun update(node: ViewportNode) {
            node.onUnplaced()
            node.viewport = viewport
        }
    }

    private class ViewportNode(var viewport: WebViewViewport) :
        Modifier.Node(), GlobalPositionAwareModifierNode, UnplacedAwareModifierNode {
        override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
            viewport.coordinates = coordinates
        }

        override fun onUnplaced() {
            viewport.coordinates = null
            viewport.layer?.clearViewport()
        }

        override fun onDetach() = onUnplaced()
    }
}
