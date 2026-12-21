package com.maxos.app.access

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.maxos.app.coworkers.UiNode

/** Copies the live accessibility tree into [UiNode]s. Password text never leaves this function. */
object NodeAdapter {
    private const val MAX_DEPTH = 60
    private const val MAX_NODES = 3_000

    fun convert(root: AccessibilityNodeInfo): UiNode {
        var count = 0
        fun walk(n: AccessibilityNodeInfo, depth: Int): UiNode {
            count++
            val r = Rect().also(n::getBoundsInScreen)
            val children = ArrayList<UiNode>(n.childCount)
            if (depth < MAX_DEPTH) {
                for (i in 0 until n.childCount) {
                    if (count >= MAX_NODES) break
                    n.getChild(i)?.let { children += walk(it, depth + 1) }
                }
            }
            val hint = Build.VERSION.SDK_INT >= 26 && n.isShowingHintText
            val text = if (n.isPassword) null else n.text?.toString()
            // A clickable row usually carries its label on a child.
            val label = text ?: n.contentDescription?.toString()
                ?: if (n.isClickable) children.firstLabel() else null
            return UiNode(
                packageName = n.packageName?.toString().orEmpty(),
                className = n.className?.toString().orEmpty(),
                text = label ?: if (hint || n.isEditable) n.hintText?.toString() else null,
                desc = n.contentDescription?.toString(),
                hint = if (n.isEditable) (n.hintText ?: n.labeledBy?.text)?.toString()?.takeIf { it.isNotBlank() } else null,
                viewId = n.viewIdResourceName,
                left = r.left, top = r.top, right = r.right, bottom = r.bottom,
                clickable = n.isClickable,
                longClickable = n.isLongClickable,
                editable = n.isEditable,
                focused = n.isFocused,
                password = n.isPassword,
                scrollable = n.isScrollable,
                checkable = n.isCheckable,
                checked = n.isChecked,
                visible = n.isVisibleToUser,
                children = children,
                handle = n
            )
        }
        return walk(root, 0)
    }

    private fun List<UiNode>.firstLabel(): String? {
        for (c in this) {
            if (c.label.isNotEmpty()) return c.label
            c.children.firstLabel()?.let { return it }
        }
        return null
    }
}
