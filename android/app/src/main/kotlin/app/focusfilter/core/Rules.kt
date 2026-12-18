package app.focusfilter.core

/**
 * What the accessibility service sees, reduced to what the rules need. The
 * Android layer adapts AccessibilityNodeInfo to this; tests use fake trees.
 */
interface NodeView {
    /** Full resource id, e.g. "com.instagram.android:id/clips_tab". */
    val viewId: String?
    val desc: String?
    val text: String?
    val selected: Boolean
    val childCount: Int
    fun child(i: Int): NodeView?
    /** Screen rectangle as [left, top, right, bottom], if known. */
    val bounds: IntArray? get() = null
    /** The view's class name, e.g. "android.webkit.WebView", if known. */
    val className: String? get() = null
}

/**
 * Matches a node by resource id (suffix after ":id/"), content description or
 * text (case-insensitive, whole string). With [mustBeSelected], the node or an
 * ancestor must be in the selected state: that is how "the Reels tab is the
 * current tab" is told apart from "the Reels tab merely exists in the tab bar".
 */
data class NodeMatcher(
    val ids: List<String> = emptyList(),
    val descs: List<String> = emptyList(),
    val texts: List<String> = emptyList(),
    val mustBeSelected: Boolean = false
) {
    fun matches(n: NodeView, selectedContext: Boolean): Boolean {
        val idOk = n.viewId?.let { vid -> ids.any { vid == it || vid.endsWith(":id/$it") } } ?: false
        val descOk = n.desc?.trim()?.let { d -> descs.any { it.equals(d, ignoreCase = true) } } ?: false
        val textOk = n.text?.trim()?.let { t -> texts.any { it.equals(t, ignoreCase = true) } } ?: false
        if (!(idOk || descOk || textOk)) return false
        return !mustBeSelected || selectedContext || n.selected || hasSelectedBelow(n, 3)
    }

    /**
     * Instagram (450.x) puts the selected flag on the tab's icon, one level below the tab itself
     * (FrameLayout feed_tab > ImageView tab_icon [selected]), so a tab also counts as selected when
     * something just underneath it is.
     */
    private fun hasSelectedBelow(n: NodeView, depth: Int): Boolean {
        if (depth <= 0) return false
        for (i in 0 until n.childCount) {
            val c = n.child(i) ?: continue
            if (c.selected || hasSelectedBelow(c, depth - 1)) return true
        }
        return false
    }
}

data class FeatureRule(val feature: String, val pkg: String, val matchers: List<NodeMatcher>)

data class Hit(val feature: String, val pkg: String)

/**
 * Default rules. These are best-effort: Instagram's and Snapchat's view ids,
 * labels and tab structure change between releases and are not documented, so
 * every rule here may need adjusting for the installed app version. The app's
 * "Capture screen" tool exists to produce exactly the data needed to correct them.
 */
object DefaultRules {
    val rules: List<FeatureRule> = listOf(
        // ---- Instagram ----
        FeatureRule(Features.IG_REELS, Packages.INSTAGRAM, listOf(
            NodeMatcher(ids = listOf("clips_tab"), descs = listOf("Reels"), mustBeSelected = true),
            // The full-screen Reels viewer, however it was reached (tab, a DM, a shared link).
            NodeMatcher(ids = listOf("clips_viewer_view_pager", "clips_viewer_clips_tab", "clips_video_container"))
        )),
        FeatureRule(Features.IG_EXPLORE, Packages.INSTAGRAM, listOf(
            NodeMatcher(ids = listOf("search_tab"), descs = listOf("Search and Explore", "Search and explore"), mustBeSelected = true)
        )),
        FeatureRule(Features.IG_STORIES, Packages.INSTAGRAM, listOf(
            NodeMatcher(ids = listOf("reel_viewer_root", "reel_viewer_texture_view", "reel_viewer_media_container", "reel_viewer_timestamp"))
        )),
        FeatureRule(Features.IG_HOME, Packages.INSTAGRAM, listOf(
            NodeMatcher(ids = listOf("feed_tab"), descs = listOf("Home"), mustBeSelected = true)
        )),
        // ---- Snapchat ----
        FeatureRule(Features.SC_SPOTLIGHT, Packages.SNAPCHAT, listOf(
            // Seen in a real dump (Snapchat 14.27): this container only exists on the Spotlight screen,
            // and Snapchat does not mark its custom tabs as "selected", so match it with no tab state.
            NodeMatcher(ids = listOf("spotlight_container")),
            NodeMatcher(ids = listOf("ngs_spotlight_icon_container"), descs = listOf("Spotlight"),
                texts = listOf("Spotlight"), mustBeSelected = true)
        )),
        FeatureRule(Features.SC_STORIES, Packages.SNAPCHAT, listOf(
            // From real dumps (Snapchat 14.27). The Stories page has friends' story circles
            // ("friend_card_frame") and a "Discover" section label. NOT the text "Stories": the Chat
            // screen has a filter button with exactly that text. The tab-bar button only has a
            // content description, so none of these match just because the tab bar exists.
            NodeMatcher(ids = listOf("friend_card_frame")),
            NodeMatcher(texts = listOf("Discover")),
            // The full-screen story viewer (reached from the Stories tab, a chat or a profile) has a
            // "Close viewer" button; none of the other screens captured so far do.
            NodeMatcher(descs = listOf("Close viewer")),
            NodeMatcher(ids = listOf("ngs_community_icon_container"), descs = listOf("Stories"),
                mustBeSelected = true)
        ))
    )

    /** Where to send the user when a section is blocked: a safe tab to click, tried in order. */
    fun escapeMatchers(pkg: String, isOn: (String) -> Boolean): List<NodeMatcher> = when (pkg) {
        Packages.INSTAGRAM -> buildList {
            if (!isOn(Features.IG_HOME)) add(NodeMatcher(ids = listOf("feed_tab"), descs = listOf("Home")))
            else {
                // Instagram always opens on Home. With Home blocked, land on the Messages inbox instead
                // (bottom-bar tab in current versions, the top-right button in older ones).
                add(NodeMatcher(ids = listOf("direct_tab"), descs = listOf("Message", "Messages", "Messenger", "Direct", "Chats")))
                add(NodeMatcher(ids = listOf("action_bar_inbox_button"), descs = listOf("Message", "Messages", "Messenger", "Direct")))
            }
            add(NodeMatcher(ids = listOf("profile_tab"), descs = listOf("Profile")))
        }
        Packages.SNAPCHAT -> listOf(
            NodeMatcher(descs = listOf("Chat"), texts = listOf("Chat")),
            NodeMatcher(descs = listOf("Camera"), texts = listOf("Camera"))
        )
        else -> emptyList()
    }

    /**
     * Where "Continue" on a block screen goes: Instagram's Messages first (wherever the blocked section was),
     * then the usual safe tabs.
     */
    fun continueMatchers(pkg: String, isOn: (String) -> Boolean): List<NodeMatcher> =
        if (pkg == Packages.INSTAGRAM) instagramMessagesMatchers() + escapeMatchers(pkg, isOn) else escapeMatchers(pkg, isOn)

    /** The Messages tab (bottom bar) or the inbox button (top bar) in Instagram. */
    fun instagramMessagesMatchers(): List<NodeMatcher> = listOf(
        NodeMatcher(ids = listOf("direct_tab"), descs = listOf("Message", "Messages", "Messenger", "Direct", "Chats")),
        NodeMatcher(ids = listOf("action_bar_inbox_button"), descs = listOf("Message", "Messages", "Messenger", "Direct"))
    )

    val watchedPackages: Set<String> = setOf(Packages.INSTAGRAM, Packages.SNAPCHAT)
}

object RuleEngine {
    const val MAX_NODES = 2500
    private const val MAX_DEPTH = 60

    /**
     * Looks through the window for the first enabled feature whose rule matches.
     * One bounded walk of the tree evaluates every rule for the package at once.
     */
    fun evaluate(pkg: String, root: NodeView?, isOn: (String) -> Boolean, rules: List<FeatureRule> = DefaultRules.rules): Hit? {
        if (root == null) return null
        val active = rules.filter { it.pkg == pkg && isOn(it.feature) }
        if (active.isEmpty()) return null
        val found = HashSet<String>()
        walk(root, false) { node, selectedContext ->
            for (r in active) {
                if (r.feature in found) continue
                if (r.matchers.any { it.matches(node, selectedContext) }) found.add(r.feature)
            }
            found.size < active.size // keep walking until every rule has been seen or the tree ends
        }
        // Report in rule order so the message is stable.
        return active.firstOrNull { it.feature in found }?.let { Hit(it.feature, pkg) }
    }

    /** First node matching any matcher, in matcher order (used to find the "safe tab" to click). */
    fun find(root: NodeView?, matchers: List<NodeMatcher>): NodeView? {
        if (root == null) return null
        for (m in matchers) {
            var result: NodeView? = null
            walk(root, false) { node, ctx ->
                if (m.matches(node, ctx)) { result = node; false } else true
            }
            if (result != null) return result
        }
        return null
    }

    /** Depth-first walk with node and depth caps; [visit] returns false to stop. */
    fun walk(root: NodeView, startSelected: Boolean, visit: (NodeView, Boolean) -> Boolean) {
        var budget = MAX_NODES
        fun go(n: NodeView, ctx: Boolean, depth: Int): Boolean {
            if (budget-- <= 0) return false
            val selected = ctx || n.selected
            if (!visit(n, selected)) return false
            if (depth >= MAX_DEPTH) return true
            for (i in 0 until n.childCount) {
                val c = n.child(i) ?: continue
                if (!go(c, selected, depth + 1)) return false
            }
            return true
        }
        go(root, startSelected, 0)
    }
}
