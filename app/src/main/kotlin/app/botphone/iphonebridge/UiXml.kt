package app.botphone.iphonebridge

/** One element of the screen, copied out of an AccessibilityNodeInfo (so the XML builder is plain Kotlin). */
data class UiNode(
    val cls: String = "", val resourceId: String = "", val text: String = "", val desc: String = "", val pkg: String = "",
    val clickable: Boolean = false, val checked: Boolean = false, val selected: Boolean = false, val password: Boolean = false,
    val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0, val children: List<UiNode> = emptyList(),
    /** What the read-only Settings guard needs (SettingsReadOnly.kt): the node can be checked, typed into or dragged (a slider). */
    val checkable: Boolean = false, val editable: Boolean = false, val progress: Boolean = false,
)

/** Builds the uiautomator dump format the control plane already parses (botphone.adb parse_ui_dump). */
object UiXml {
    const val MAX_NODES = 1500
    const val MAX_TEXT = 500

    fun build(root: UiNode?): String = build(listOfNotNull(root))

    /** One tree per window, topmost first; the node budget is shared, so the topmost window is read first and in full. */
    fun build(roots: List<UiNode>): String {
        val sb = StringBuilder("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">")
        var count = 0
        fun walk(n: UiNode, index: Int) {
            if (count >= MAX_NODES) return
            count++
            val text = if (n.password) "" else n.text.take(MAX_TEXT)  // never ship a password field's contents
            sb.append("<node index=\"").append(index).append("\" text=\"").append(esc(text))
                .append("\" resource-id=\"").append(esc(n.resourceId)).append("\" class=\"").append(esc(n.cls))
                .append("\" package=\"").append(esc(n.pkg)).append("\" content-desc=\"").append(esc(n.desc.take(MAX_TEXT)))
                .append("\" checked=\"").append(n.checked).append("\" clickable=\"").append(n.clickable)
                .append("\" selected=\"").append(n.selected).append("\" password=\"").append(n.password)
                .append("\" bounds=\"[").append(n.left).append(',').append(n.top).append("][").append(n.right).append(',')
                .append(n.bottom).append("]\"")
            if (n.checkable) sb.append(" checkable=\"true\"")
            if (n.editable) sb.append(" editable=\"true\"")
            if (n.progress) sb.append(" progress=\"true\"")
            if (n.children.isEmpty()) sb.append(" />") else {
                sb.append(">")
                n.children.forEachIndexed { i, c -> walk(c, i) }
                sb.append("</node>")
            }
        }
        roots.forEachIndexed { i, r -> walk(r, i) }
        return sb.append("</hierarchy>").toString()
    }

    fun esc(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) when {
            c == '&' -> sb.append("&amp;")
            c == '<' -> sb.append("&lt;")
            c == '>' -> sb.append("&gt;")
            c == '"' -> sb.append("&quot;")
            c.code < 0x20 && c != '\n' && c != '\t' -> {}  // XML 1.0 cannot carry other control characters
            else -> sb.append(c)
        }
        return sb.toString()
    }
}
