package dev.youdroid.mobideck.desktop.server.editor

import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import kotlinx.serialization.json.JsonObject

// The deck editor's edit operations. Reference: `ProfileEdit` in desktop-companion/src/profile-editor.ts
// and `T3Edit` (folders) in src/follow/editor.ts. Every edit is applied by the pure
// [ProfileEdits.apply] to the RAW profile.json object, so fields this build does not know survive.
//
// Phase 3 added `setStrip` and the follow-app edits (profile-editor.ts `setStrip`, follow/editor.ts).
// Phase 4 (CLIPBOARD) added the snippet library edits (snippets/edit.ts) and "Add clipboard page"
// (clipboard/page-edit.ts).

/** An application picked from the installed-apps list. */
data class AppChoice(
    val name: String,
    /** macOS `.app` path / Windows `.lnk` path. */
    val path: String,
)

/**
 * A key built by the action catalogue (`catalog/ActionCatalog`), never by the window directly. The
 * editor picks the final unique id and the slot. Reference: `NewKey` in action-catalog.ts.
 */
data class NewKey(
    /** `<kind>-<slug>`; the editor appends `-2`, `-3`, … on collision. */
    val idBase: String,
    val label: String,
    /** A v1.3 icon name (`deck/KeyIcons.ICON_NAMES`), or null for the automatic one. */
    val icon: String? = null,
    /** What a tap runs; null for toggle keys (the toggle defines what runs). */
    val action: JsonObject? = null,
    /** v1.4 on/off key, raw (phase 3 types it). */
    val toggle: JsonObject? = null,
    /** v1.4 self-updating key, raw (phase 3 types it). */
    val live: JsonObject? = null,
    /** True writes `"image": null`: turns off the automatic app picture of an openApp action. */
    val noImage: Boolean = false,
)

/** Which of a key's actions an edit targets. */
enum class KeyGesture(val field: String) {
    Tap("action"),
    Hold("holdAction"),
    Double("doubleAction"),
}

sealed interface ProfileEdit {
    data class AddApp(val pageId: String, val app: AppChoice, val slot: Int? = null) : ProfileEdit

    data class SetApp(val keyId: String, val app: AppChoice) : ProfileEdit

    data class AddKey(val pageId: String, val key: NewKey, val slot: Int? = null) : ProfileEdit

    /** Gives an existing key the catalogue-built action, label and icon; keeps id, slot, colours. */
    data class ReplaceAction(val keyId: String, val key: NewKey) : ProfileEdit

    /** v1.3 named icon; null = automatic (derived from the action / the app's picture). */
    data class SetIcon(val keyId: String, val icon: String?) : ProfileEdit

    /** [toSlot] null = first free slot of the target page (a no-op on the same page). */
    data class MoveKey(val keyId: String, val toPageId: String, val toSlot: Int? = null) : ProfileEdit

    data class RemoveKey(val keyId: String) : ProfileEdit

    data class RenameKey(val keyId: String, val label: String) : ProfileEdit

    /**
     * Kotlin-only (the Electron window edits colours in the raw file): the key's calm colours and
     * glyph. For each field, null leaves it as is, [KeyStyle.CLEAR] removes it.
     */
    data class SetKeyStyle(
        val keyId: String,
        val background: String? = null,
        val foreground: String? = null,
        val glyph: String? = null,
    ) : ProfileEdit

    data class AddPage(val name: String) : ProfileEdit

    data class RenamePage(val pageId: String, val name: String) : ProfileEdit

    /** Only empty pages, never the last one. */
    data class RemovePage(val pageId: String) : ProfileEdit

    /** v1.4: a key's tap / hold / double-tap runs [action] (built by the catalogue or the multi-step editor). */
    data class SetGestureAction(val keyId: String, val gesture: KeyGesture, val action: JsonObject, val label: String? = null) : ProfileEdit

    /** v1.4: removes a key's hold / double-tap action. [gesture] must not be [KeyGesture.Tap]. */
    data class ClearGestureAction(val keyId: String, val gesture: KeyGesture) : ProfileEdit

    /** v1.4: a folder key on [pageId] plus a new hidden page (Back key in slot 0) it opens. */
    data class AddFolder(val pageId: String, val name: String, val slot: Int? = null) : ProfileEdit

    /** v1.4: removes a folder key and its page (only when the folder holds nothing but Back keys). */
    data class RemoveFolder(val keyId: String) : ProfileEdit

    /**
     * v1.2: the `touchStrip` block (profile-editor.ts `setStrip`). Null leaves a field as is;
     * [controls] are `strip` control ids (`brightness`, `volume`, `mute`, `playPause`, `previous`,
     * `next`), written in the given order.
     */
    data class SetStrip(
        val enabled: Boolean? = null,
        val escape: Boolean? = null,
        val functionKeys: Boolean? = null,
        val controls: List<String>? = null,
    ) : ProfileEdit

    /** v1.4: [match] (app name, bundle id or exe; case-insensitive) shows [pageId] (follow/editor.ts `setFollowApp`). */
    data class SetFollowApp(val pageId: String, val match: String) : ProfileEdit

    /** v1.4: [match] no longer switches pages. */
    data class RemoveFollowApp(val match: String) : ProfileEdit

    /**
     * v1.4: the `followApps` switches (follow/editor.ts `setFollowApps`). Null leaves a field as is;
     * [defaultPage] = [FollowApps.NO_DEFAULT] removes the default page.
     */
    data class SetFollowApps(val enabled: Boolean? = null, val defaultPage: String? = null) : ProfileEdit

    // -- CLIPBOARD (phase 4) --

    /**
     * v1.4 snippets (edit.ts `setSnippet`): adds a snippet when [id] is null (its id comes from the
     * name, made unique) or changes the name and text of snippet [id] (other fields kept).
     */
    data class SetSnippet(val id: String?, val name: String, val text: String) : ProfileEdit

    /** v1.4 (edit.ts `removeSnippet`): only a snippet no action uses. */
    data class RemoveSnippet(val id: String) : ProfileEdit

    /**
     * v1.4 (page-edit.ts `addClipboardPage`): a page of "paste recent clipboard item n" keys, [count]
     * of them (null: as many as fit, at most [ClipboardPage.DEFAULT_KEYS]).
     */
    data class AddClipboardPage(val count: Int? = null) : ProfileEdit
}

/** clipboard/page-edit.ts constants. */
object ClipboardPage {
    const val NAME = "Clipboard"
    const val DEFAULT_KEYS = 8
}

object FollowApps {
    /** Pass as [ProfileEdit.SetFollowApps.defaultPage] to remove the default page. */
    const val NO_DEFAULT = ""
}

object KeyStyle {
    /** Pass as a [ProfileEdit.SetKeyStyle] field to remove it from the key. */
    const val CLEAR = ""
}

sealed interface EditOutcome {
    /** [profile] is the whole new profile.json object; [pageId] / [keyId] are what the editor should select. */
    data class Ok(val profile: JsonObject, val config: ProfileConfig, val pageId: String? = null, val keyId: String? = null) : EditOutcome

    /** User-facing reason; nothing changed. */
    data class Failed(val message: String) : EditOutcome
}
