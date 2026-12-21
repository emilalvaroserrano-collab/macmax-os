package com.maxos.app.coworkers

/** Platform-independent snapshot of an accessibility node. [handle] keeps the real node for the Actuator. */
data class UiNode(
    val packageName: String = "",
    val className: String = "",
    val text: String? = null,
    val desc: String? = null,
    /** Placeholder or label the app gives an input field. */
    val hint: String? = null,
    val viewId: String? = null,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val focused: Boolean = false,
    val password: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val visible: Boolean = true,
    val children: List<UiNode> = emptyList(),
    val handle: Any? = null
) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val area get() = (right - left).toLong() * (bottom - top)
    val interactive get() = clickable || longClickable || editable || scrollable
    val label: String get() = (text?.takeIf { it.isNotBlank() } ?: desc ?: "").trim()
}
