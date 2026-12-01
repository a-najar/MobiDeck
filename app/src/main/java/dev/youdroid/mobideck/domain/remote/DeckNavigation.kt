package dev.youdroid.mobideck.domain.remote

/**
 * Where the phone is in a deck (PROTOCOL.md v1.4 folders and follow-app): a page of the normal
 * swipe ([pageIndex] into [RemoteProfile.visiblePages]), possibly inside folders ([folderStack],
 * outermost first; the last entry is the page on screen).
 */
data class DeckLocation(val pageIndex: Int = 0, val folderStack: List<String> = emptyList()) {
    val inFolder: Boolean get() = folderStack.isNotEmpty()
}

/**
 * Phone-side deck navigation. Pure: no I/O, no clock, no Android. Folder and back keys are handled
 * here and never reach the desktop.
 */
object DeckNavigation {

    /** Id of the synthetic Back key the phone adds to a folder page that has none. */
    const val SYNTHETIC_BACK_KEY_ID = "\u0000back"

    /**
     * Opens [pageId] from a folder key. A hidden page is pushed onto the stack (at most
     * [FolderRules.MAX_DEPTH] deep; a page already on the stack unwinds back to it instead of
     * looping). A key that names a *visible* page just shows that page. Unknown ids are ignored.
     */
    fun openFolder(profile: RemoteProfile, location: DeckLocation, pageId: String): DeckLocation {
        val page = profile.pageById(pageId) ?: return location
        if (!page.hidden) return showVisible(profile, location, pageId)
        val stack = location.folderStack
        val existing = stack.indexOf(pageId)
        return when {
            existing >= 0 -> location.copy(folderStack = stack.take(existing + 1))
            stack.size >= FolderRules.MAX_DEPTH -> location
            else -> location.copy(folderStack = stack + pageId)
        }
    }

    /** Leaves the innermost folder (a no-op on a normal page). */
    fun back(location: DeckLocation): DeckLocation =
        if (location.inFolder) location.copy(folderStack = location.folderStack.dropLast(1)) else location

    /**
     * Where a `showPage` hint takes the phone, or null to stay put: the user turned following off,
     * a key is held, or the page is unknown. Jumping clears the folder stack; a hidden page
     * becomes the only open folder (over the current swipe page).
     */
    fun followHint(
        profile: RemoteProfile,
        location: DeckLocation,
        pageId: String,
        followEnabled: Boolean,
        keyHeld: Boolean,
    ): DeckLocation? {
        if (!followEnabled || keyHeld) return null
        val page = profile.pageById(pageId) ?: return null
        return if (page.hidden) location.copy(folderStack = listOf(pageId)) else showVisible(profile, location, pageId)
    }

    /** The folder page on screen, or null when a normal (swipe) page is showing. */
    fun currentFolder(profile: RemoteProfile, location: DeckLocation): RemotePage? =
        location.folderStack.lastOrNull()?.let(profile::pageById)

    /**
     * Drops stack entries that no longer exist (or are no longer hidden) in [profile], so a stale
     * stack can never point at a missing page, and keeps it within [FolderRules.MAX_DEPTH].
     */
    fun sanitize(profile: RemoteProfile, stack: List<String>): List<String> =
        stack.takeWhile { id -> profile.pageById(id)?.hidden == true }.take(FolderRules.MAX_DEPTH)

    /**
     * Names for the folder bar: the swipe page the folders were opened from, then each folder
     * ("Main › Tools › Git").
     */
    fun breadcrumb(profile: RemoteProfile, location: DeckLocation): List<String> {
        val root = profile.visiblePages.getOrNull(location.pageIndex)?.name
        val folders = location.folderStack.mapNotNull { profile.pageById(it)?.name }
        return listOfNotNull(root) + folders
    }

    /**
     * The folder page as the phone draws it: a page without a back key gets one in the first slot
     * when that slot is free, so there is always a way out on the keys themselves (the folder bar
     * and system Back are the other ways).
     */
    fun withWayOut(page: RemotePage, backLabel: String): RemotePage {
        if (page.keys.any { it.isBack } || page.keyAt(0) != null) return page
        val back = RemoteKey(
            id = SYNTHETIC_BACK_KEY_ID,
            slot = 0,
            label = backLabel,
            glyph = null,
            backgroundRgb = null,
            foregroundRgb = null,
            iconName = BACK_ICON,
            isBack = true,
        )
        return page.copy(keys = listOf(back) + page.keys)
    }

    /**
     * Applies a tap on [keyId] if it is a navigation key (folder / back, including the synthetic
     * Back key), or returns null for every other key — those are pressed on the desktop as usual.
     * Key ids are unique within a profile.
     */
    fun navigate(profile: RemoteProfile, location: DeckLocation, keyId: String): DeckLocation? {
        if (keyId == SYNTHETIC_BACK_KEY_ID) return back(location)
        val key = profile.pages.firstNotNullOfOrNull { page -> page.keys.firstOrNull { it.id == keyId } } ?: return null
        return when {
            key.folderPageId != null -> openFolder(profile, location, key.folderPageId)
            key.isBack -> back(location)
            else -> null
        }
    }

    private fun showVisible(profile: RemoteProfile, location: DeckLocation, pageId: String): DeckLocation {
        val index = profile.visiblePages.indexOfFirst { it.id == pageId }
        return if (index < 0) location else DeckLocation(pageIndex = index, folderStack = emptyList())
    }

    private const val BACK_ICON = "back"
}
