package dev.youdroid.mobideck.desktop.server.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigKey
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.ProfileLimits
import dev.youdroid.mobideck.desktop.server.deck.StructuralActionValidator
import dev.youdroid.mobideck.desktop.server.deck.isIconName
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.follow.FollowLimits
import dev.youdroid.mobideck.desktop.server.storage.formatErrors
import dev.youdroid.mobideck.desktop.server.actions.SnippetExpansion
import dev.youdroid.mobideck.desktop.server.snippets.SnippetLimits
import dev.youdroid.mobideck.desktop.server.snippets.snippetUsage
import dev.youdroid.mobideck.desktop.server.strip.ControlId
import dev.youdroid.mobideck.desktop.server.strip.StripLimits
import java.util.Locale
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure deck edits. Reference: `applyEdit` in desktop-companion/src/profile-editor.ts (and the folder
 * transforms of src/follow/editor.ts). Each edit runs on a deep copy of the raw profile.json object
 * (unknown fields at every level survive) and the result is re-validated with the normal profile
 * validator before it is returned; the input is never changed.
 */
object ProfileEdits {
    private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    private val COLOR = Regex("^#[0-9A-Fa-f]{6}$")
    private val CONTROL_CHARS = Regex("[\\u0000-\\u001f\\u007f]")
    private const val MAX_ID_BASE = 56

    fun apply(
        profile: JsonObject,
        edit: ProfileEdit,
        platform: Platform,
        validator: ActionValidator = StructuralActionValidator,
    ): EditOutcome {
        val config = when (val before = validateProfileConfig(profile, validator)) {
            is ConfigResult.Ok -> before.config
            is ConfigResult.Invalid -> return EditOutcome.Failed("profile.json has errors; fix them first:\n${formatErrors(before.errors)}")
        }
        @Suppress("UNCHECKED_CAST")
        val copy = profile.toMutable() as Raw
        val draft = Transforms(copy, config, platform).run(edit)
        if (draft is Draft.Failed) return EditOutcome.Failed(draft.message)
        draft as Draft.Done
        val json = copy.toJson() as JsonObject
        return when (val after = validateProfileConfig(json, validator)) {
            is ConfigResult.Ok -> EditOutcome.Ok(json, after.config, draft.pageId, draft.keyId)
            is ConfigResult.Invalid -> EditOutcome.Failed("That change would make profile.json invalid:\n${formatErrors(after.errors)}")
        }
    }

    /** The first slot of [page] no key uses, or null when the page is full. */
    internal fun firstFreeSlot(page: Raw, slots: Int): Int? {
        val used = keysOf(page).mapNotNull { it.int("slot") }.toSet()
        return (0 until slots).firstOrNull { it !in used }
    }

    private sealed interface Draft {
        data class Done(val pageId: String? = null, val keyId: String? = null) : Draft

        data class Failed(val message: String) : Draft
    }

    private sealed interface Placement {
        data class At(val page: Raw, val slot: Int) : Placement

        data class Refused(val message: String) : Placement
    }

    private data class Located(val page: Raw, val index: Int, val key: Raw)

    /** One edit on [profile] (already a copy; mutated in place). */
    private class Transforms(val profile: Raw, val config: ProfileConfig, val platform: Platform) {
        private val pages get() = pagesOf(profile)
        private val slotCount get() = (profile.int("columns") ?: 0) * (profile.int("rows") ?: 0)

        fun run(edit: ProfileEdit): Draft = when (edit) {
            is ProfileEdit.AddApp -> addApp(edit)
            is ProfileEdit.SetApp -> setApp(edit)
            is ProfileEdit.AddKey -> addKey(edit)
            is ProfileEdit.ReplaceAction -> replaceAction(edit)
            is ProfileEdit.SetIcon -> setIcon(edit)
            is ProfileEdit.MoveKey -> moveKey(edit)
            is ProfileEdit.RemoveKey -> removeKey(edit.keyId)
            is ProfileEdit.RenameKey -> renameKey(edit.keyId, edit.label)
            is ProfileEdit.SetKeyStyle -> setKeyStyle(edit)
            is ProfileEdit.AddPage -> addPage(edit.name)
            is ProfileEdit.RenamePage -> renamePage(edit.pageId, edit.name)
            is ProfileEdit.RemovePage -> removePage(edit.pageId)
            is ProfileEdit.SetGestureAction -> setGestureAction(edit)
            is ProfileEdit.ClearGestureAction -> clearGestureAction(edit)
            is ProfileEdit.AddFolder -> addFolder(edit)
            is ProfileEdit.RemoveFolder -> removeFolder(edit.keyId)
            is ProfileEdit.SetStrip -> setStrip(edit)
            is ProfileEdit.SetFollowApp -> setFollowApp(edit)
            is ProfileEdit.RemoveFollowApp -> removeFollowApp(edit.match)
            is ProfileEdit.SetFollowApps -> setFollowApps(edit)
            // -- CLIPBOARD (phase 4) --
            is ProfileEdit.SetSnippet -> setSnippet(edit)
            is ProfileEdit.RemoveSnippet -> removeSnippet(edit.id)
            is ProfileEdit.AddClipboardPage -> addClipboardPage(edit.count)
        }

        // -----------------------------------------------------------------------------------------
        // Lookups

        private fun findPage(pageId: String): Raw? = pages.firstOrNull { it.string("id") == pageId }

        private fun locateKey(keyId: String): Located? {
            for (page in pages) {
                val index = keysOf(page).indexOfFirst { it.string("id") == keyId }
                if (index >= 0) return Located(page, index, keysOf(page)[index])
            }
            return null
        }

        private fun parsedKey(keyId: String): ConfigKey? = config.findKey(keyId)

        private fun allKeyIds(): MutableSet<String> = pages.flatMapTo(mutableSetOf()) { page -> keysOf(page).mapNotNull { it.string("id") } }

        private fun allPageIds(): Set<String> = pages.mapNotNullTo(mutableSetOf()) { it.string("id") }

        private fun Raw.id(): String = string("id").orEmpty()

        private fun platformKey(): String? = when (platform) {
            Platform.Mac -> "mac"
            Platform.Windows -> "windows"
            Platform.Unsupported -> null
        }

        private fun openAppAction(key: String, path: String): Raw =
            linkedMapOf<String, Any?>(key to linkedMapOf<String, Any?>("type" to JsonPrimitive("openApp"), "app" to JsonPrimitive(path)))

        private fun done(page: Raw? = null, keyId: String? = null) = Draft.Done(page?.id(), keyId)

        private fun gone(what: String = "key") = Draft.Failed("That $what no longer exists.")

        // -----------------------------------------------------------------------------------------
        // Pages

        private fun addPage(name: String): Draft {
            if (pages.size >= ProfileLimits.MAX_PAGES) return Draft.Failed("A profile can have at most ${ProfileLimits.MAX_PAGES} pages.")
            val trimmed = name.trim()
            if (trimmed.isEmpty() || trimmed.length > ProfileLimits.MAX_PAGE_NAME) {
                return Draft.Failed("Page names must be 1–${ProfileLimits.MAX_PAGE_NAME} characters.")
            }
            val id = uniqueId(slugify(trimmed, "page"), allPageIds())
            pages += linkedMapOf<String, Any?>("id" to JsonPrimitive(id), "name" to JsonPrimitive(trimmed), "keys" to mutableListOf<Any?>())
            return Draft.Done(pageId = id)
        }

        private fun nextPageName(base: String): String {
            val names = pages.mapNotNull { it.string("name") }.toSet()
            if (base !in names) return base
            return generateSequence(2) { it + 1 }.map { "$base $it" }.first { it !in names }
        }

        /** The requested free slot, or the first free one — on an overflow page named [overflowPage] if full. */
        private fun placeNewKey(pageId: String, requested: Int?, overflowPage: String): Placement {
            val page = findPage(pageId) ?: return Placement.Refused("That page no longer exists.")
            if (requested != null) {
                if (requested !in 0 until slotCount) return Placement.Refused("That slot is outside the grid.")
                if (keysOf(page).any { it.int("slot") == requested }) return Placement.Refused("That slot is already taken.")
                return Placement.At(page, requested)
            }
            firstFreeSlot(page, slotCount)?.let { return Placement.At(page, it) }
            // Current page is full: an earlier overflow page ("Actions", "Actions 2", …) with room, else a new one.
            val overflow = Regex("^${Regex.escape(overflowPage)}( \\d+)?$")
            for (candidate in pages) {
                if (!overflow.matches(candidate.string("name").orEmpty())) continue
                firstFreeSlot(candidate, slotCount)?.let { return Placement.At(candidate, it) }
            }
            return when (val created = addPage(nextPageName(overflowPage))) {
                is Draft.Failed -> Placement.Refused("This page is full and ${created.message.replaceFirstChar { it.lowercaseChar() }}")
                is Draft.Done -> Placement.At(findPage(created.pageId!!)!!, 0)
            }
        }

        private fun renamePage(pageId: String, name: String): Draft {
            val page = findPage(pageId) ?: return gone("page")
            val trimmed = name.trim()
            if (trimmed.isEmpty() || trimmed.length > ProfileLimits.MAX_PAGE_NAME) {
                return Draft.Failed("Page names must be 1–${ProfileLimits.MAX_PAGE_NAME} characters.")
            }
            page["name"] = JsonPrimitive(trimmed)
            return Draft.Done(pageId = pageId)
        }

        private fun removePage(pageId: String): Draft {
            val index = pages.indexOfFirst { it.string("id") == pageId }
            if (index < 0) return gone("page")
            if (keysOf(pages[index]).isNotEmpty()) return Draft.Failed("Only empty pages can be deleted. Move or remove its keys first.")
            if (pages.size <= ProfileLimits.MIN_PAGES) return Draft.Failed("A profile needs at least one page.")
            pages.removeAt(index)
            dropFollowAppsFor(pageId)
            return done(pages[minOf(index, pages.lastIndex)])
        }

        /** v1.4: a deleted page can't stay a follow-app target (follow/editor.ts `dropFollowAppsFor`). */
        private fun dropFollowAppsFor(pageId: String) {
            val block = profile.objectAt("followApps") ?: return
            block.listAt("apps")?.let { apps ->
                apps.removeAll { entry -> (entry as? Raw)?.string("page") == pageId }
            }
            if (block.string("defaultPage") == pageId) block.remove("defaultPage")
        }

        // -----------------------------------------------------------------------------------------
        // Keys

        private fun addApp(edit: ProfileEdit.AddApp): Draft {
            val side = platformKey() ?: return Draft.Failed("Apps can only be added on macOS or Windows.")
            val placed = when (val p = placeNewKey(edit.pageId, edit.slot, "Apps")) {
                is Placement.Refused -> return Draft.Failed(p.message)
                is Placement.At -> p
            }
            val id = uniqueId("app-${slugify(edit.app.name, "app")}", allKeyIds())
            // No glyph, colours or image: the icon comes automatically from the openApp action.
            keysOf(placed.page) += linkedMapOf<String, Any?>(
                "id" to JsonPrimitive(id),
                "slot" to JsonPrimitive(placed.slot),
                "label" to JsonPrimitive(fitText(edit.app.name, ProfileLimits.MAX_LABEL)),
                "action" to openAppAction(side, edit.app.path),
            )
            return done(placed.page, id)
        }

        private fun keyFields(key: NewKey): Raw = linkedMapOf<String, Any?>("label" to JsonPrimitive(fitText(key.label, ProfileLimits.MAX_LABEL))).apply {
            key.icon?.let { put("icon", JsonPrimitive(it)) }
            if (key.noImage) put("image", JsonNull)
            key.action?.let { put("action", it.toMutable()) }
            key.toggle?.let { put("toggle", it.toMutable()) }
            key.live?.let { put("live", it.toMutable()) }
        }

        private fun addKey(edit: ProfileEdit.AddKey): Draft {
            val placed = when (val p = placeNewKey(edit.pageId, edit.slot, "Actions")) {
                is Placement.Refused -> return Draft.Failed(p.message)
                is Placement.At -> p
            }
            val base = if (ID.matches(edit.key.idBase)) edit.key.idBase else "key"
            val id = uniqueId(base.take(MAX_ID_BASE).trimEnd('-'), allKeyIds())
            keysOf(placed.page) += linkedMapOf<String, Any?>("id" to JsonPrimitive(id), "slot" to JsonPrimitive(placed.slot)).apply { putAll(keyFields(edit.key)) }
            return done(placed.page, id)
        }

        private fun replaceAction(edit: ProfileEdit.ReplaceAction): Draft {
            val found = locateKey(edit.keyId) ?: return gone()
            // The old face belonged to the old action; so did a toggle / live definition.
            listOf("glyph", "icon", "image", "action", "toggle", "live").forEach(found.key::remove)
            found.key.putAll(keyFields(edit.key))
            return done(found.page, edit.keyId)
        }

        private fun setIcon(edit: ProfileEdit.SetIcon): Draft {
            val found = locateKey(edit.keyId) ?: return gone()
            val key = found.key
            if (edit.icon == null) {
                key.remove("icon")
                // `image: null` only hid the picture so the chosen icon showed; automatic brings it back.
                if (key["image"] == JsonNull) key.remove("image")
            } else {
                if (!isIconName(edit.icon)) return Draft.Failed("That icon is not in the list.")
                key["icon"] = JsonPrimitive(edit.icon)
                // A picture wins over an icon on the phone, so a chosen icon replaces the key's picture.
                val hasAutoPicture = "image" !in key && singleOpenApp(parsedKey(edit.keyId)?.action, platform) != null
                if (key.string("image") != null || hasAutoPicture) key["image"] = JsonNull
            }
            return done(found.page, edit.keyId)
        }

        private fun setApp(edit: ProfileEdit.SetApp): Draft {
            val side = platformKey() ?: return Draft.Failed("Apps can only be set on macOS or Windows.")
            val found = locateKey(edit.keyId) ?: return gone()
            val key = found.key
            val wasApp = singleOpenApp(parsedKey(edit.keyId)?.action, platform) != null
            val action = key.objectAt("action")
            if (wasApp && action != null && "type" !in action) {
                action[side] = openAppAction(side, edit.app.path)[side] // keep the other platform's app
            } else {
                key["action"] = openAppAction(side, edit.app.path)
            }
            if (!wasApp) {
                // Was another kind of action: its icon and glyph described that action, not the app.
                key.remove("icon")
                key.remove("glyph")
            }
            key["label"] = JsonPrimitive(fitText(edit.app.name, ProfileLimits.MAX_LABEL))
            key.remove("image") // a different app → its own automatic icon
            return done(found.page, edit.keyId)
        }

        private fun moveKey(edit: ProfileEdit.MoveKey): Draft {
            val source = locateKey(edit.keyId) ?: return gone()
            val target = findPage(edit.toPageId) ?: return gone("page")
            val fromSlot = source.key.int("slot")
            val samePage = target === source.page
            val unchanged = Draft.Done(edit.toPageId, edit.keyId)

            val toSlot = edit.toSlot ?: run {
                if (samePage) return unchanged
                firstFreeSlot(target, slotCount) ?: return Draft.Failed("“${target.string("name")}” is full.")
            }
            if (toSlot !in 0 until slotCount) return Draft.Failed("That slot is outside the grid.")
            if (samePage && toSlot == fromSlot) return unchanged

            val targetKeys = keysOf(target)
            val occupantIndex = targetKeys.indexOfFirst { it.int("slot") == toSlot }
            val occupant = targetKeys.getOrNull(occupantIndex)
            when {
                samePage -> {
                    occupant?.set("slot", JsonPrimitive(fromSlot))
                    source.key["slot"] = JsonPrimitive(toSlot)
                }
                occupant != null -> {
                    // Swap across pages, each key taking the other's place in its array.
                    occupant["slot"] = JsonPrimitive(fromSlot)
                    source.key["slot"] = JsonPrimitive(toSlot)
                    keysOf(source.page)[source.index] = occupant
                    targetKeys[occupantIndex] = source.key
                }
                else -> {
                    keysOf(source.page).removeAt(source.index)
                    source.key["slot"] = JsonPrimitive(toSlot)
                    targetKeys += source.key
                }
            }
            return unchanged
        }

        private fun removeKey(keyId: String): Draft {
            val found = locateKey(keyId) ?: return gone()
            keysOf(found.page).removeAt(found.index)
            return done(found.page)
        }

        private fun renameKey(keyId: String, label: String): Draft {
            val found = locateKey(keyId) ?: return gone()
            val trimmed = cleanText(label)
            if (trimmed.length > ProfileLimits.MAX_LABEL) return Draft.Failed("Labels can be at most ${ProfileLimits.MAX_LABEL} characters.")
            found.key["label"] = JsonPrimitive(trimmed)
            return done(found.page, keyId)
        }

        private fun setKeyStyle(edit: ProfileEdit.SetKeyStyle): Draft {
            val found = locateKey(edit.keyId) ?: return gone()
            for ((field, value) in listOf("background" to edit.background, "foreground" to edit.foreground)) {
                when {
                    value == null -> Unit
                    value == KeyStyle.CLEAR -> found.key.remove(field)
                    !COLOR.matches(value) -> return Draft.Failed("Colours must be #RRGGBB.")
                    else -> found.key[field] = JsonPrimitive(value)
                }
            }
            when (val glyph = edit.glyph) {
                null -> Unit
                KeyStyle.CLEAR -> found.key.remove("glyph")
                else -> {
                    val trimmed = glyph.trim()
                    if (trimmed.isEmpty() || trimmed.length > ProfileLimits.MAX_GLYPH) {
                        return Draft.Failed("A glyph is 1–${ProfileLimits.MAX_GLYPH} characters (an emoji or a symbol).")
                    }
                    found.key["glyph"] = JsonPrimitive(trimmed)
                }
            }
            return done(found.page, edit.keyId)
        }

        // -----------------------------------------------------------------------------------------
        // Gestures (multi-step.ts `gestureBlocker`, `mergeForPlatform`)

        private fun setGestureAction(edit: ProfileEdit.SetGestureAction): Draft {
            val found = locateKey(edit.keyId)
            val parsed = parsedKey(edit.keyId)
            if (found == null || parsed == null) return gone()
            gestureBlocker(parsed, edit.gesture)?.let { return Draft.Failed(it) }
            val previous = when (edit.gesture) {
                KeyGesture.Tap -> parsed.action
                KeyGesture.Hold -> parsed.holdAction
                KeyGesture.Double -> parsed.doubleAction
            }
            found.key[edit.gesture.field] = mergeForPlatform(previous, edit.action, platform).toMutable()
            if (edit.label != null && edit.gesture == KeyGesture.Tap) {
                val label = cleanText(edit.label)
                if (label.length > ProfileLimits.MAX_LABEL) return Draft.Failed("Labels can be at most ${ProfileLimits.MAX_LABEL} characters.")
                found.key["label"] = JsonPrimitive(label)
            }
            return done(found.page, edit.keyId)
        }

        private fun clearGestureAction(edit: ProfileEdit.ClearGestureAction): Draft {
            if (edit.gesture == KeyGesture.Tap) return Draft.Failed("Only hold and double-tap actions can be removed.")
            val found = locateKey(edit.keyId) ?: return gone()
            found.key.remove(edit.gesture.field)
            return done(found.page, edit.keyId)
        }

        // -----------------------------------------------------------------------------------------
        // Folders (follow/editor.ts)

        private fun addFolder(edit: ProfileEdit.AddFolder): Draft {
            val parentIndex = pages.indexOfFirst { it.string("id") == edit.pageId }
            if (parentIndex < 0) return gone("page")
            if (pages.size >= ProfileLimits.MAX_PAGES) {
                return Draft.Failed("A profile can have at most ${ProfileLimits.MAX_PAGES} pages, and a folder is a page.")
            }
            val name = cleanText(edit.name)
            if (name.isEmpty() || name.length > ProfileLimits.MAX_PAGE_NAME) {
                return Draft.Failed("Folder names must be 1–${ProfileLimits.MAX_PAGE_NAME} characters.")
            }
            val parent = pages[parentIndex]
            val slot = edit.slot ?: firstFreeSlot(parent, slotCount)
                ?: return Draft.Failed("“${parent.string("name")}” is full. Make room for the folder key first.")
            if (slot !in 0 until slotCount) return Draft.Failed("That slot is outside the grid.")
            if (keysOf(parent).any { it.int("slot") == slot }) return Draft.Failed("That slot is already taken.")

            val base = slugify(name, "folder")
            val pageId = uniqueId(base, allPageIds())
            val keyIds = allKeyIds()
            val folderKeyId = uniqueId("folder-$base".take(MAX_ID_BASE).trimEnd('-'), keyIds)
            keyIds += folderKeyId
            val backKeyId = uniqueId("${pageId.take(MAX_ID_BASE).trimEnd('-')}-back", keyIds)

            keysOf(parent) += linkedMapOf<String, Any?>(
                "id" to JsonPrimitive(folderKeyId),
                "slot" to JsonPrimitive(slot),
                "label" to JsonPrimitive(fitText(name, ProfileLimits.MAX_LABEL)),
                "folder" to JsonPrimitive(pageId),
            )
            // Right after its parent, so the editor's tabs keep a folder next to where it lives.
            val backKey = linkedMapOf<String, Any?>(
                "id" to JsonPrimitive(backKeyId),
                "slot" to JsonPrimitive(0),
                "label" to JsonPrimitive("Back"),
                "back" to JsonPrimitive(true),
            )
            pages.add(
                parentIndex + 1,
                linkedMapOf<String, Any?>(
                    "id" to JsonPrimitive(pageId),
                    "name" to JsonPrimitive(name),
                    "hidden" to JsonPrimitive(true),
                    "keys" to mutableListOf<Any?>(backKey),
                ),
            )
            return Draft.Done(pageId, folderKeyId)
        }

        private fun removeFolder(keyId: String): Draft {
            val found = locateKey(keyId) ?: return gone()
            val target = found.key.string("folder") ?: return Draft.Failed("That key is not a folder.")
            keysOf(found.page).removeAt(found.index)
            val parentId = found.page.id()
            // Another folder key may open the same page; then only this key goes.
            val stillUsed = pages.any { page -> keysOf(page).any { it.string("folder") == target } }
            val pageIndex = pages.indexOfFirst { it.string("id") == target }
            if (stillUsed || pageIndex < 0) return Draft.Done(pageId = parentId)
            val folderPage = pages[pageIndex]
            if (keysOf(folderPage).any { it["back"] != JsonPrimitive(true) }) {
                return Draft.Failed("“${folderPage.string("name")}” still has keys. Move or remove them first.")
            }
            pages.removeAt(pageIndex)
            dropFollowAppsFor(target)
            return Draft.Done(pageId = parentId)
        }

        // -----------------------------------------------------------------------------------------
        // Touch strip (profile-editor.ts `setStrip`): switches and control order; items / apps untouched.

        private fun setStrip(edit: ProfileEdit.SetStrip): Draft {
            if (edit.enabled == null && edit.escape == null && edit.functionKeys == null && edit.controls == null) {
                return Draft.Failed("Nothing to change.")
            }
            edit.controls?.let { controls ->
                if (controls.size > StripLimits.MAX_CONTROLS) return Draft.Failed("The strip has room for at most ${StripLimits.MAX_CONTROLS} controls.")
                if (controls.any { ControlId.fromWire(it) == null }) return Draft.Failed("That control is not available.")
                if (controls.toSet().size != controls.size) return Draft.Failed("Each control can be shown once.")
            }
            val strip = profile.objectAt("touchStrip") ?: linkedMapOf<String, Any?>()
            edit.enabled?.let { strip["enabled"] = JsonPrimitive(it) }
            edit.escape?.let { strip["escape"] = JsonPrimitive(it) }
            edit.functionKeys?.let { strip["functionKeys"] = JsonPrimitive(it) }
            edit.controls?.let { controls -> strip["controls"] = controls.mapTo(mutableListOf<Any?>()) { JsonPrimitive(it) } }
            profile["touchStrip"] = strip
            return Draft.Done()
        }

        // -----------------------------------------------------------------------------------------
        // Follow the frontmost app (follow/editor.ts)

        private fun followBlock(): Raw {
            profile.objectAt("followApps")?.let { existing ->
                if (existing.listAt("apps") == null) existing["apps"] = mutableListOf<Any?>()
                return existing
            }
            return linkedMapOf<String, Any?>("apps" to mutableListOf<Any?>()).also { profile["followApps"] = it }
        }

        private fun sameMatch(entry: Any?, match: String): Boolean =
            (entry as? Raw)?.string("match")?.trim()?.lowercase(Locale.ROOT) == match.trim().lowercase(Locale.ROOT)

        private fun setFollowApp(edit: ProfileEdit.SetFollowApp): Draft {
            if (findPage(edit.pageId) == null) return gone("page")
            val match = edit.match.trim()
            if (match.isEmpty() || match.length > FollowLimits.MAX_MATCH || CONTROL_CHARS.containsMatchIn(match)) return Draft.Failed("Pick an app from the list.")
            val block = followBlock()
            val apps = block.listAt("apps")!!.filterNotTo(mutableListOf()) { sameMatch(it, match) }
            if (apps.size >= FollowLimits.MAX_APPS) return Draft.Failed("At most ${FollowLimits.MAX_APPS} apps can switch pages.")
            apps += linkedMapOf<String, Any?>("match" to JsonPrimitive(match), "page" to JsonPrimitive(edit.pageId))
            block["apps"] = apps
            return Draft.Done(pageId = edit.pageId)
        }

        private fun removeFollowApp(match: String): Draft {
            val noLonger = Draft.Failed("That app no longer switches pages.")
            val apps = profile.objectAt("followApps")?.listAt("apps") ?: return noLonger
            val index = apps.indexOfFirst { sameMatch(it, match) }
            if (index < 0) return noLonger
            @Suppress("UNCHECKED_CAST")
            val entry = apps.removeAt(index) as Raw
            return Draft.Done(pageId = entry.string("page"))
        }

        private fun setFollowApps(edit: ProfileEdit.SetFollowApps): Draft {
            if (edit.enabled == null && edit.defaultPage == null) return Draft.Failed("Nothing to change.")
            val defaultPage = edit.defaultPage
            if (defaultPage != null && defaultPage != FollowApps.NO_DEFAULT && findPage(defaultPage) == null) return gone("page")
            val block = followBlock()
            edit.enabled?.let { block["enabled"] = JsonPrimitive(it) }
            when (defaultPage) {
                null -> Unit
                FollowApps.NO_DEFAULT -> block.remove("defaultPage")
                else -> block["defaultPage"] = JsonPrimitive(defaultPage)
            }
            return Draft.Done()
        }

        // -----------------------------------------------------------------------------------------
        // -- CLIPBOARD (phase 4) --: the snippet library (snippets/edit.ts) and "Add clipboard page"
        // (clipboard/page-edit.ts).

        private fun snippetLibrary(): MutableList<Any?> =
            profile.listAt("snippets") ?: mutableListOf<Any?>().also { profile["snippets"] = it }

        private fun setSnippet(edit: ProfileEdit.SetSnippet): Draft {
            val name = edit.name.replace(JS_WHITESPACE, " ").trim()
            if (name.isEmpty() || name.length > SnippetLimits.MAX_NAME) return Draft.Failed("Snippet names must be 1–${SnippetLimits.MAX_NAME} characters.")
            val text = edit.text.replace(CRLF, "\n")
            if (text.isBlank()) return Draft.Failed("Enter the text of the snippet.")
            if (text.length > SnippetLimits.MAX_TEXT) return Draft.Failed("A snippet can be at most ${SnippetLimits.MAX_TEXT} characters.")
            if (CONTROL_EXCEPT_TAB_NL.containsMatchIn(text)) return Draft.Failed("The text contains control characters.")
            (SnippetExpansion.parseTemplate(text) as? SnippetExpansion.Template.Invalid)?.let { return Draft.Failed("Check the placeholders: ${it.message}.") }
            val snippets = snippetLibrary()
            if (edit.id != null) {
                @Suppress("UNCHECKED_CAST")
                val existing = snippets.firstOrNull { (it as? Raw)?.string("id") == edit.id } as Raw? ?: return gone("snippet")
                existing["name"] = JsonPrimitive(name)
                existing["text"] = JsonPrimitive(text)
                return Draft.Done()
            }
            if (snippets.size >= SnippetLimits.MAX_SNIPPETS) return Draft.Failed("A profile can have at most ${SnippetLimits.MAX_SNIPPETS} snippets.")
            val taken = snippets.mapTo(mutableSetOf()) { (it as? Raw)?.string("id").orEmpty() }
            val id = uniqueId(slugify(name, "snippet"), taken)
            snippets += linkedMapOf<String, Any?>("id" to JsonPrimitive(id), "name" to JsonPrimitive(name), "text" to JsonPrimitive(text))
            return Draft.Done()
        }

        private fun removeSnippet(id: String): Draft {
            if (!ID.matches(id)) return gone("snippet")
            val snippets = snippetLibrary()
            val index = snippets.indexOfFirst { (it as? Raw)?.string("id") == id }
            if (index < 0) return gone("snippet")
            val used = snippetUsage(profile, id)
            if (used > 0) {
                val keys = if (used == 1) "a key" else "$used keys"
                val those = if (used == 1) "that key" else "those keys"
                return Draft.Failed("This snippet is used by $keys. Change or remove $those first.")
            }
            snippets.removeAt(index)
            if (snippets.isEmpty()) profile.remove("snippets")
            return Draft.Done()
        }

        private fun addClipboardPage(count: Int?): Draft {
            if (pages.size >= ProfileLimits.MAX_PAGES) return Draft.Failed("A profile can have at most ${ProfileLimits.MAX_PAGES} pages.")
            val wanted = count ?: ClipboardPage.DEFAULT_KEYS
            val maxKeys = dev.youdroid.mobideck.desktop.server.actions.ActionValidator.MAX_CLIP_INDEX + 1
            if (wanted < 1 || wanted > maxKeys) return Draft.Failed("Choose 1–$maxKeys clipboard keys.")
            val n = minOf(wanted, slotCount)
            val name = nextPageName(ClipboardPage.NAME)
            val pageId = uniqueId("clipboard", allPageIds())
            val keyIds = allKeyIds()
            val keys = MutableList<Any?>(n) { i ->
                val keyId = uniqueId("clip-${i + 1}", keyIds).also { keyIds += it }
                linkedMapOf<String, Any?>(
                    "id" to JsonPrimitive(keyId),
                    "slot" to JsonPrimitive(i),
                    "label" to JsonPrimitive("Clip ${i + 1}"),
                    "icon" to JsonPrimitive("clipboard"),
                    "action" to linkedMapOf<String, Any?>("type" to JsonPrimitive("pasteClip"), "index" to JsonPrimitive(i)),
                )
            }
            pages += linkedMapOf<String, Any?>("id" to JsonPrimitive(pageId), "name" to JsonPrimitive(name), "keys" to keys)
            return Draft.Done(pageId = pageId)
        }
    }

    // CLIPBOARD (phase 4): snippet text may hold newlines and tabs; other control characters are refused.
    private val CONTROL_EXCEPT_TAB_NL = Regex("[\\u0000-\\u0008\\u000b-\\u001f\\u007f]")
    private val CRLF = Regex("\\r\\n?")

    // JavaScript's whitespace class (edit.ts collapses names with it).
    private val JS_WHITESPACE = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+")
}

/** Why a key can't have [gesture] edited, or null. Reference: multi-step.ts `gestureBlocker`. */
fun gestureBlocker(key: ConfigKey, gesture: KeyGesture): String? = when {
    key.folder != null || key.back -> "Folder and back keys work on the phone and cannot run actions."
    gesture == KeyGesture.Tap && key.toggle != null ->
        "A tap on this key switches it on and off; give it a hold or double-tap action instead."
    else -> null
}

/**
 * A plain [next] action replaces only this platform's side of a platform-variant [previous] action.
 * Reference: multi-step.ts `mergeForPlatform`.
 */
fun mergeForPlatform(previous: JsonObject?, next: JsonObject, platform: Platform): JsonObject {
    if (previous == null || "type" in previous || "type" !in next) return next
    val side = when (platform) {
        Platform.Mac -> "mac"
        Platform.Windows -> "windows"
        Platform.Unsupported -> return next
    }
    return JsonObject(previous + (side to next))
}

/** The app [action] opens when, on [platform], it is exactly one `openApp`. Reference: images/source.ts. */
fun singleOpenApp(action: JsonObject?, platform: Platform): String? {
    if (action == null) return null
    val type = (action["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (type == null) {
        val side = when (platform) {
            Platform.Mac -> "mac"
            Platform.Windows -> "windows"
            Platform.Unsupported -> return null
        }
        return singleOpenApp(action[side] as? JsonObject, platform)
    }
    return if (type == "openApp") (action["app"] as? JsonPrimitive)?.takeIf { it.isString }?.content else null
}
