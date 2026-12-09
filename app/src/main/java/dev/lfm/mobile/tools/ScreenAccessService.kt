package dev.lfm.mobile.tools

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference

/**
 * User-enabled accessibility service behind the screen tools. It never acts on its own and ignores events:
 * the agent reads the current window only when read_screen runs, and acts only through tap/type/scroll/back.
 * Screen text is untrusted data for the model; password fields are masked.
 */
class ScreenAccessService : AccessibilityService() {
    companion object {
        private var current = WeakReference<ScreenAccessService>(null)
        val connected: Boolean get() = current.get() != null
        private const val MAX_ELEMENTS = 60
        private const val MAX_TEXT = 80
    }

    /** Elements from the last read_screen, numbered from 1, so tap_element can refer to them. */
    private var snapshot: List<AccessibilityNodeInfo> = emptyList()

    override fun onServiceConnected() { current = WeakReference(this); dev.lfm.mobile.diagnostics.EventLog.i("screen.service", "screen control connected") }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { if (current.get() === this) current = WeakReference(null); dev.lfm.mobile.diagnostics.EventLog.i("screen.service", "screen control disconnected"); super.onDestroy() }

    object Tools {
        private fun service(): ScreenAccessService = current.get()
            ?: throw ToolFailure("ACCESSIBILITY_DISABLED", "Enable Local Agents screen control in Device access (Android accessibility settings)", true)

        fun readScreen(ownPackage: String): ToolOutcome = service().read(ownPackage)
        fun tap(id: Int): ToolOutcome = service().tap(id)
        fun type(text: String): ToolOutcome = service().type(text)
        fun scroll(down: Boolean): ToolOutcome = service().scroll(down)
        fun back(): ToolOutcome {
            check(service().performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) { "Android refused the back action" }
            return ToolOutcome(JSONObject().put("status", "back_pressed"))
        }
    }

    private fun root(): AccessibilityNodeInfo =
        rootInActiveWindow ?: throw ToolFailure("SCREEN_UNAVAILABLE", "No readable window is in front (lock screen or protected app?)")

    private fun read(ownPackage: String): ToolOutcome {
        val root = root()
        val pkg = root.packageName?.toString() ?: "unknown"
        if (pkg == ownPackage) throw ToolFailure("OWN_APP_IN_FRONT", "Local Agents itself is in front; open the target app first (open_app)")
        val found = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty() && found.size < MAX_ELEMENTS) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
            if (node.isClickable || node.isEditable || node.isCheckable || node.isScrollable || label(node) != null) found += node
            for (i in 0 until node.childCount) node.getChild(i)?.let { queue.addLast(it) }
        }
        snapshot = found
        val elements = JSONArray()
        found.forEachIndexed { i, n -> elements.put("[${i + 1}] ${describe(n)}") }
        return ToolOutcome(JSONObject().put("app", pkg).put("elements", elements)
            .put("truncated", found.size >= MAX_ELEMENTS))
    }

    private fun label(n: AccessibilityNodeInfo): String? {
        val raw = when {
            n.isPassword -> "••••"
            !n.text.isNullOrBlank() -> n.text.toString()
            !n.contentDescription.isNullOrBlank() -> n.contentDescription.toString()
            !n.hintText.isNullOrBlank() -> n.hintText.toString()
            else -> return null
        }
        return raw.replace(Regex("\\s+"), " ").trim().take(MAX_TEXT)
    }

    private fun describe(n: AccessibilityNodeInfo): String {
        val kind = when {
            n.isEditable -> "EditText"
            n.isCheckable -> "Toggle"
            n.isClickable -> if (n.className?.endsWith("ImageButton") == true || n.className?.endsWith("ImageView") == true) "IconButton" else "Button"
            n.isScrollable -> "List"
            else -> "Text"
        }
        val flags = buildList {
            if (n.isFocused) add("focused")
            if (n.isCheckable) add(if (n.isChecked) "on" else "off")
            if (!n.isEnabled) add("disabled")
        }
        return "$kind '${label(n) ?: ""}'" + if (flags.isEmpty()) "" else " (${flags.joinToString()})"
    }

    private fun element(id: Int): AccessibilityNodeInfo {
        if (snapshot.isEmpty()) throw ToolFailure("NO_SCREEN_READ", "Call read_screen first")
        val node = snapshot.getOrNull(id - 1) ?: throw ToolFailure("ELEMENT_NOT_FOUND", "No element [$id]; the last read had ${snapshot.size}")
        if (!node.refresh()) throw ToolFailure("SCREEN_CHANGED", "The screen changed since read_screen; read it again")
        return node
    }

    private fun signature(): Int = rootInActiveWindow?.let { r ->
        var hash = r.packageName.hashCode()
        val queue = ArrayDeque(listOf(r)); var seen = 0
        while (queue.isNotEmpty() && seen < 200) {
            val n = queue.removeFirst(); seen++
            hash = 31 * hash + (n.text?.toString()?.hashCode() ?: 0) + n.childCount
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.addLast(it) }
        }
        hash
    } ?: 0

    private fun afterAction(data: JSONObject, before: Int): ToolOutcome {
        Thread.sleep(600)
        snapshot = emptyList()   // ids are stale after an action
        return ToolOutcome(data.put("screen_changed", signature() != before))
    }

    private fun tap(id: Int): ToolOutcome {
        var node: AccessibilityNodeInfo? = element(id)
        while (node != null && !node.isClickable) node = node.parent
        val target = node ?: throw ToolFailure("NOT_TAPPABLE", "Element [$id] and its parents cannot be tapped")
        if (!target.isEnabled) throw ToolFailure("NOT_TAPPABLE", "Element [$id] is disabled")
        val before = signature()
        if (!target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) throw ToolFailure("ACTION_FAILED", "The app ignored the tap on [$id]")
        return afterAction(JSONObject().put("tapped", id), before)
    }

    private fun type(text: String): ToolOutcome {
        val field = root().findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: snapshot.firstOrNull { it.refresh() && it.isEditable }
            ?: throw ToolFailure("NO_TEXT_FIELD", "No text field is focused; tap one first")
        if (field.isPassword) throw ToolFailure("PASSWORD_FIELD", "The agent does not type into password fields", true)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val before = signature()
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) throw ToolFailure("ACTION_FAILED", "The app did not accept the text")
        return afterAction(JSONObject().put("typed_characters", text.length), before)
    }

    private fun scroll(down: Boolean): ToolOutcome {
        val queue = ArrayDeque(listOf(root())); var list: AccessibilityNodeInfo? = null; var best = -1
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isScrollable && n.isVisibleToUser) {
                val area = Rect().also { n.getBoundsInScreen(it) }.let { it.width() * it.height() }
                if (area > best) { best = area; list = n }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.addLast(it) }
        }
        val target = list ?: throw ToolFailure("NOT_SCROLLABLE", "Nothing on this screen scrolls")
        val before = signature()
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (!target.performAction(action)) throw ToolFailure("ACTION_FAILED", "Already at the ${if (down) "bottom" else "top"}")
        return afterAction(JSONObject().put("scrolled", if (down) "down" else "up"), before)
    }
}
