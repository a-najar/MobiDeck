package dev.youdroid.mobideck.desktop.server.strip

import kotlinx.coroutines.flow.StateFlow

/**
 * The window's view of the Touch strip (the reference's `getStrip` / `setStripPreview` /
 * `onStripChanged`): what phones see now and where its app region came from. The strip's settings
 * are edited through the deck editor (`ProfileEdit.SetStrip`).
 */
interface StripApi {
    val preview: StateFlow<StripPreview>

    /**
     * While the Touch strip screen is visible the strip follows the app in front even with no phone
     * connected (the watchers run), so the preview is live.
     */
    fun holdPreview(active: Boolean)
}
