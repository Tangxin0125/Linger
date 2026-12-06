package com.linger.wear.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize

internal fun Modifier.shareExitTouch(isClosing: () -> Boolean): Modifier =
    then(ExitTouchElement(isClosing))

private data class ExitTouchElement(val isClosing: () -> Boolean) : ModifierNodeElement<ExitTouchNode>() {
    override fun create() = ExitTouchNode(isClosing)
    override fun update(node: ExitTouchNode) { node.isClosing = isClosing }
    override fun InspectorInfo.inspectableProperties() { name = "shareExitTouch" }
}

private class ExitTouchNode(var isClosing: () -> Boolean) : Modifier.Node(), PointerInputModifierNode {
    override fun sharePointerInputWithSiblings(): Boolean = isClosing()
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit
    override fun onCancelPointerInput() = Unit
}
