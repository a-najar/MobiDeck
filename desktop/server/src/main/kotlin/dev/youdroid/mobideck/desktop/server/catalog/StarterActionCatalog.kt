package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.ActionValidator
import dev.youdroid.mobideck.desktop.server.actions.HttpUrls
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.ProfileLimits
import dev.youdroid.mobideck.desktop.server.deck.deriveIcon
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import dev.youdroid.mobideck.desktop.server.editor.NewKey
import dev.youdroid.mobideck.desktop.server.editor.cleanText
import dev.youdroid.mobideck.desktop.server.editor.gestureBlocker
import dev.youdroid.mobideck.desktop.server.editor.slugify
import java.net.URI
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A stand-in [ActionCatalog] with three entries of the reference catalogue (Play/Pause, Mute, Open
 * website…), built exactly as action-catalog.ts builds them, so the editor UI can add keys before
 * the ACTIONS agent lands the full port (which replaces this class in the app wiring). Multi-step
 * editing loads single actions only.
 */
class StarterActionCatalog : ActionCatalog {
    private data class Entry(
        val id: String,
        val category: ActionCategoryId,
        val name: String,
        val icon: String,
        val defaultLabel: String,
        val form: ActionForm,
        val build: (ActionParams) -> CatalogBuild,
    )

    private val entries = listOf(
        Entry("play-pause", ActionCategoryId.Media, "Play/Pause", "play-pause", "Play/Pause", ActionForm.Media) { params ->
            val player = params.player?.takeIf { it.isNotEmpty() }
            if (player != null && player !in PLAYERS) {
                CatalogBuild.Refused("Choose a player: ${PLAYERS.joinToString(" or ")}.")
            } else {
                key("media", labelOr(params, "Play/Pause"), "media", "play-pause", media("playPause", player))
            }
        },
        Entry("mute", ActionCategoryId.Sound, "Mute", "mute", "Mute", ActionForm.None) { params ->
            key("sound", labelOr(params, "Mute"), "sound", "mute", media("mute", null))
        },
        Entry("open-website", ActionCategoryId.Custom, "Open website…", "globe", "Website", ActionForm.Url, ::buildUrl),
    )

    override fun view(platform: Platform): ActionCatalogView = ActionCatalogView(
        platform = platform,
        categories = ActionCategoryId.entries.map { category ->
            ActionCategoryView(
                category,
                entries.filter { it.category == category }.map {
                    ActionEntryView(it.id, it.name, it.icon, it.defaultLabel, it.form, available = platform != Platform.Unsupported)
                },
            )
        },
        players = PLAYERS,
        limits = ActionInputLimits(
            label = ProfileLimits.MAX_LABEL,
            text = ActionValidator.MAX_TEXT_LENGTH,
            url = ActionValidator.MAX_URL_LENGTH,
            command = ActionValidator.MAX_SHELL_LENGTH,
        ),
        multiStep = MultiStepLimits(
            maxSteps = ActionValidator.MAX_MULTI_ACTIONS,
            maxDelayMs = ActionValidator.MAX_MULTI_DELAY_MS,
            maxStepDelayMs = ActionValidator.MAX_DELAY_STEP_MS,
            maxTotalDelayMs = ActionValidator.MAX_MULTI_TOTAL_DELAY_MS,
            defaultDelayMs = ActionValidator.DEFAULT_MULTI_DELAY_MS,
        ),
    )

    override fun build(entryId: String, params: ActionParams, context: CatalogContext): CatalogBuild {
        val entry = entries.firstOrNull { it.id == entryId } ?: return CatalogBuild.Refused("That action is not in the list.")
        if (context.platform == Platform.Unsupported) return CatalogBuild.Refused("“${entry.name}” is not available on this computer.")
        return entry.build(params)
    }

    override fun describe(action: JsonObject, platform: Platform): ActionSummary {
        val type = (action["type"] as? JsonPrimitive)?.content ?: "action"
        return ActionSummary(title = type, icon = deriveIcon(action, platform))
    }

    override fun keySteps(config: ProfileConfig, keyId: String, gesture: KeyGesture, platform: Platform): KeyStepsResult {
        val key = config.findKey(keyId) ?: return KeyStepsResult.Refused("That key no longer exists.")
        gestureBlocker(key, gesture)?.let { return KeyStepsResult.Refused(it) }
        val action = when (gesture) {
            KeyGesture.Tap -> key.action
            KeyGesture.Hold -> key.holdAction
            KeyGesture.Double -> key.doubleAction
        }
        val steps = listOfNotNull(action?.let { StepView.Action(describe(it, platform)) })
        return KeyStepsResult.Loaded(KeyStepsView(keyId, gesture, key.label, ActionValidator.DEFAULT_MULTI_DELAY_MS, steps))
    }

    override fun assembleSteps(
        config: ProfileConfig,
        keyId: String?,
        gesture: KeyGesture,
        steps: List<StepRequest>,
        delayMs: Int,
        context: CatalogContext,
    ): StepsBuild {
        val single = steps.singleOrNull() as? StepRequest.Entry ?: return StepsBuild.Refused("Multi-step actions need the full action catalogue.")
        return when (val built = build(single.entryId, single.params, context)) {
            is CatalogBuild.Refused -> StepsBuild.Refused(built.message)
            is CatalogBuild.Built -> built.key.action?.let(StepsBuild::Built) ?: StepsBuild.Refused("That action cannot be a step.")
        }
    }

    private fun buildUrl(params: ActionParams): CatalogBuild {
        val raw = params.url?.trim().orEmpty()
        if (raw.isEmpty()) return CatalogBuild.Refused("Enter a web address.")
        if (raw.length > ActionValidator.MAX_URL_LENGTH) {
            return CatalogBuild.Refused("Web addresses can be at most ${ActionValidator.MAX_URL_LENGTH} characters.")
        }
        // "example.com" is what people type: assume https.
        val withScheme = if (SCHEME.containsMatchIn(raw)) raw else "https://$raw"
        val url = HttpUrls.normalise(withScheme) ?: return CatalogBuild.Refused("Enter a web address starting with http:// or https://.")
        val host = runCatching { URI(url).host }.getOrNull().orEmpty().removePrefix("www.")
        return key("url", labelOr(params, host), "link", "globe", buildJsonObject {
            put("type", "openUrl")
            put("url", url)
        })
    }

    private companion object {
        val PLAYERS = listOf("Music", "Spotify")
        val SCHEME = Regex("^[a-z][a-z0-9+.-]*:", RegexOption.IGNORE_CASE)

        fun labelOr(params: ActionParams, fallback: String): String = params.label?.let(::cleanText)?.takeIf { it.isNotEmpty() } ?: fallback

        fun key(kind: String, label: String, slugFallback: String, icon: String, action: JsonObject): CatalogBuild =
            CatalogBuild.Built(NewKey(idBase = "$kind-${slugify(label, slugFallback)}", label = label, icon = icon, action = action))

        fun media(command: String, player: String?): JsonObject = buildJsonObject {
            put("type", "media")
            put("command", command)
            player?.let { put("app", it) }
        }
    }
}
