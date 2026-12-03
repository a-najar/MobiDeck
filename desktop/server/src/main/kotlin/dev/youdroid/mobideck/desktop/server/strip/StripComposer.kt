package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.deriveIcon
import dev.youdroid.mobideck.desktop.server.editor.singleOpenApp
import dev.youdroid.mobideck.desktop.server.follow.FrontmostAppInfo
import dev.youdroid.mobideck.protocol.ServerMessage
import dev.youdroid.mobideck.protocol.ServerMessages
import dev.youdroid.mobideck.protocol.StripAppDto
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Builds the wire `strip` message for the current frontmost app, plus the id → binding table the
// server resolves `press` / `slide` against. PURE: everything it needs is passed in. Reference:
// desktop-companion/src/strip/compose.ts.

/** What a strip id does: run an action, or drive a system slider. */
sealed interface StripBinding {
    data class Action(val action: JsonObject, val label: String) : StripBinding

    data class Slider(val slider: SliderId) : StripBinding
}

data class SliderState(val value: Double, val step: Double)

/** Where the app region came from (for the window's preview and for tests). */
enum class RegionSource(val wire: String) {
    ProfileApp("profile-app"),
    BuiltInApp("built-in-app"),
    ProfileItems("profile-items"),
    Fallback("fallback"),
    Disabled("disabled"),
}

data class ComposeInput(
    val config: StripConfig,
    val platform: Platform,
    val app: FrontmostAppInfo?,
    /** Hash of the frontmost app's icon, once it has been extracted. */
    val appImage: String? = null,
    /** Strip image key ([stripImageKey]) → hash, from the profile's image resolution. */
    val images: Map<String, String> = emptyMap(),
    /** Sliders this computer can drive, with their current values. */
    val sliders: Map<SliderId, SliderState> = emptyMap(),
)

data class ComposedStrip(val message: ServerMessage.Strip, val bindings: Map<String, StripBinding>, val source: RegionSource)

val EMPTY_STRIP: ServerMessage.Strip = ServerMessages.strip(app = null, escape = null, items = emptyList(), controls = emptyList(), functionKeys = false)

/** Images of strip items are resolved with the profile under these keys (never valid key ids). */
fun stripImageKey(scope: String, itemId: String): String = "${StripIds.STRIP_PREFIX}$scope/$itemId"

/** A user-defined strip button that may have an image: [image] as written (null = absent), [action] for the automatic one. */
data class StripImageWant(val key: String, val image: JsonElement?, val action: JsonObject)

/** Every user-defined strip button that may have an image (explicit, or automatic for openApp). */
fun stripImageWants(config: StripConfig?): List<StripImageWant> {
    if (config == null) return emptyList()
    val out = mutableListOf<StripImageWant>()
    fun add(scope: String, items: List<StripItemConfig>) {
        items.filterIsInstance<StripButtonConfig>().forEach { out += StripImageWant(stripImageKey(scope, it.id), it.image, it.action) }
    }
    config.items?.let { add("items", it) }
    config.apps.forEachIndexed { i, entry -> add("apps/$i", entry.items) }
    return out
}

private class Region(val items: List<StripItemConfig>, val scope: String?, val source: RegionSource)

private fun chooseRegion(config: StripConfig, app: FrontmostAppInfo?): Region {
    if (app != null) {
        val index = config.apps.indexOfFirst { appKeyMatches(app, it.match) }
        if (index >= 0) return Region(config.apps[index].items, "apps/$index", RegionSource.ProfileApp)
        if (config.builtInApps) builtInDefaultFor(app)?.let { return Region(it.items, null, RegionSource.BuiltInApp) }
    }
    config.items?.let { return Region(it, "items", RegionSource.ProfileItems) }
    return Region(FALLBACK_ITEMS, null, RegionSource.Fallback)
}

fun composeStrip(input: ComposeInput): ComposedStrip {
    val config = input.config
    val bindings = LinkedHashMap<String, StripBinding>()
    if (!config.enabled) return ComposedStrip(EMPTY_STRIP, bindings, RegionSource.Disabled)

    var escape: JsonObject? = null
    if (config.escape) {
        escape = buildJsonObject {
            put("kind", "button")
            put("id", StripIds.ESCAPE_ID)
            put("label", "esc")
            put("icon", "escape")
        }
        bindings[StripIds.ESCAPE_ID] = StripBinding.Action(ESCAPE_ACTION, "esc")
    }

    // Controls first, so a built-in that also appears in the app region keeps its control-strip place.
    val taken = bindings.keys.toMutableSet()
    val controls = mutableListOf<JsonElement>()
    for (control in config.controls.take(StripLimits.MAX_CONTROLS)) {
        val wireId = "${StripIds.STRIP_PREFIX}${control.wire}"
        val slider = control.slider
        if (slider != null) {
            val state = input.sliders[slider] ?: continue // no backend for it on this computer
            val face = SLIDER_FACES.getValue(slider)
            controls += buildJsonObject {
                put("kind", "slider")
                put("id", wireId)
                put("label", face.label)
                put("icon", face.icon)
                put("value", state.value)
                put("step", state.step)
            }
            bindings[wireId] = StripBinding.Slider(slider)
            taken += wireId
        } else {
            toWire(builtinItem(control.wire), scope = null, input, bindings, taken)?.let { controls += it }
        }
    }

    val region = chooseRegion(config, input.app)
    val items = mutableListOf<JsonElement>()
    for (item in region.items) {
        if (items.size >= StripLimits.MAX_ITEMS) break
        val wire = if (item is StripBuiltinRef) toWire(builtinItem(item.id), null, input, bindings, taken) else toWire(item, region.scope, input, bindings, taken)
        wire?.let { items += it }
    }

    val app = input.app?.let { StripAppDto(it.name, input.appImage) }
    return ComposedStrip(ServerMessages.strip(app, escape, items, controls, config.functionKeys), bindings, region.source)
}

/** One item → wire, registering its bindings. Null when its id is already taken. */
private fun toWire(
    item: StripItemConfig,
    scope: String?,
    input: ComposeInput,
    bindings: MutableMap<String, StripBinding>,
    taken: MutableSet<String>,
): JsonObject? {
    val id = "${StripIds.STRIP_PREFIX}${item.id}"
    if (!taken.add(id)) return null
    return when (item) {
        is StripScrubberConfig -> {
            val entries = item.items.take(StripLimits.MAX_SCRUBBER_ITEMS).mapIndexed { i, entry ->
                val entryId = "$id/${i + 1}"
                bindings[entryId] = StripBinding.Action(entry.action, entry.label.ifEmpty { entry.glyph ?: item.label })
                val icon = entry.icon ?: if (entry.glyph == null) deriveIcon(entry.action, input.platform) else null
                buildJsonObject {
                    put("id", entryId)
                    put("label", entry.label)
                    icon?.let { put("icon", it) }
                    entry.glyph?.let { put("glyph", it) }
                }
            }
            buildJsonObject {
                put("kind", "scrubber")
                put("id", id)
                put("label", item.label)
                put("items", JsonArray(entries))
                item.icon?.let { put("icon", it) }
                item.glyph?.let { put("glyph", it) }
            }
        }
        is StripButtonConfig -> {
            bindings[id] = StripBinding.Action(item.action, item.label)
            val image = scope?.let { input.images[stripImageKey(it, item.id)] }
            val automaticImage = item.image == null && singleOpenApp(item.action, input.platform) != null
            val icon = item.icon ?: if (item.image == null && !automaticImage) deriveIcon(item.action, input.platform) else null
            buildJsonObject {
                put("kind", "button")
                put("id", id)
                put("label", item.label)
                icon?.let { put("icon", it) }
                item.glyph?.let { put("glyph", it) }
                image?.let { put("image", it) }
                item.background?.let { put("background", it) }
            }
        }
        is StripBuiltinRef -> error("built-ins are expanded by the caller")
    }
}
