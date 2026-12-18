package app.focusfilter.core

/**
 * Finds the part of Snapchat's Stories page that shows public content (the "Discover" section and its story tiles),
 * so a cover can be drawn over just that, leaving the row of friends' stories above it usable.
 * Ids and labels are from a real capture of Snapchat 14.29: friends are "friend_card_frame" circles, the section label
 * has the text "Discover", and the tiles are "df_large_story".
 */
object PublicStories {
    data class Region(val left: Int, val top: Int, val right: Int, val bottom: Int)

    private fun usable(b: IntArray?): Boolean =
        b != null && b.size == 4 && b[2] > b[0] && b[3] > b[1] && b[0] > -100_000 && b[2] < 100_000 && b[1] > -100_000 && b[3] < 100_000

    fun region(root: NodeView?): Region? {
        if (root == null) return null
        var tileTop = Int.MAX_VALUE
        var discoverTop = Int.MAX_VALUE
        var navTop = Int.MAX_VALUE
        var headerBottom = 0
        var rootRight = 0
        var rootBottom = 0
        var onStoriesPage = false
        var viewerOpen = false
        RuleEngine.walk(root, false) { n, _ ->
            val b = n.bounds
            val id = n.viewId?.substringAfter(":id/")
            if (id == "friend_card_frame" || id == "df_large_story") onStoriesPage = true
            if (usable(b)) {
                b!!
                if (n.desc == "Close viewer" && b[0] >= 0 && b[2] <= 100_000) viewerOpen = true
                rootRight = maxOf(rootRight, b[2])
                rootBottom = maxOf(rootBottom, b[3])
                when {
                    id == "df_large_story" -> tileTop = minOf(tileTop, b[1])
                    n.text == "Discover" -> discoverTop = minOf(discoverTop, b[1])
                    id == "ngs_map_icon_container" || id == "ngs_chat_icon_container" || id == "ngs_camera_icon_container" ||
                        id == "ngs_community_icon_container" || id == "ngs_spotlight_icon_container" -> navTop = minOf(navTop, b[1])
                    n.text == "Stories" && id != null -> headerBottom = maxOf(headerBottom, b[3])
                }
            }
            true
        }
        if (!onStoriesPage || viewerOpen) return null
        val first = minOf(tileTop, discoverTop)
        if (first == Int.MAX_VALUE) return null
        val top = maxOf(first, headerBottom)
        val bottom = if (navTop != Int.MAX_VALUE) navTop else rootBottom
        if (rootRight <= 0 || bottom - top < 80) return null
        return Region(0, top, rootRight, bottom)
    }

    private val timeOnly = Regex("^(just now|\\d+\\s*(s|sec|secs|m|min|mins|h|hr|hrs|d|w)\\.?\\s*ago)$", RegexOption.IGNORE_CASE)

    /**
     * True when a full-screen story is open and it is not recognisably a friend's. Seen in real captures of
     * Snapchat 14.29: a friend's story header says only how long ago it was posted ("22h ago") and has a
     * notification bell; a suggested person's says "<name> from Quick Add • 10h ago" and has an "Add" button.
     * Public stories have not been captured, so anything that is not clearly a friend's counts as not a friend's.
     * Only parts that are really on screen count: the previous and next stories sit left and right, off screen.
     * While the header has not loaded yet there is nothing to judge, so it is left alone.
     */
    fun strangerStoryOpen(root: NodeView?): Boolean {
        if (root == null) return false
        val rb = root.bounds
        val screenRight = if (usable(rb)) rb!![2] else 1080
        var viewer = false
        var header = false
        var friend = false
        var stranger = false
        RuleEngine.walk(root, false) { n, _ ->
            val b = n.bounds
            if (n.desc == "Close viewer" && usable(b) && b!![0] in 0 until screenRight) viewer = true
            if (usable(b) && b!![0] < screenRight && b[2] > 0) {
                val id = n.viewId?.substringAfter(":id/")?.substringAfterLast('/')
                val text = (n.text ?: n.desc ?: "").trim()
                when (id) {
                    "chrome_title" -> header = true
                    "chrome_subtitle" -> {
                        header = true
                        if (text.contains("Quick Add", ignoreCase = true)) stranger = true
                        else if (timeOnly.matches(text)) friend = true
                    }
                    "chrome_subscribe_button" -> if (text.equals("Add", ignoreCase = true)) stranger = true
                    "notification_opt_in_view" -> friend = true
                }
            }
            true
        }
        return viewer && header && (stranger || !friend)
    }
}
