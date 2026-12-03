package dev.youdroid.mobideck.desktop.server.catalog

import dev.youdroid.mobideck.desktop.server.actions.ActionValidator
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.deck.ProfileLimits
import dev.youdroid.mobideck.desktop.server.editor.KeyGesture
import kotlinx.serialization.json.JsonObject

/**
 * The full action catalogue: the port of desktop-companion/src/action-catalog.ts (entries, builders,
 * view) and src/multi-step.ts (describe, key steps, assembling). PURE: no I/O. The only place a key's
 * action is assembled from what the picker sends (an entry id + checked parameters).
 */
class ReferenceActionCatalog : ActionCatalog {
    override fun view(platform: Platform): ActionCatalogView = ActionCatalogView(
        platform = platform,
        categories = ActionCategoryId.entries.map { category ->
            ActionCategoryView(
                category,
                CatalogEntries.ENTRIES.filter { it.category == category }.map { entry ->
                    ActionEntryView(
                        id = entry.id,
                        name = entry.names[platform] ?: entry.name,
                        icon = entry.icon,
                        defaultLabel = entry.labels[platform] ?: entry.defaultLabel,
                        form = entry.form,
                        hint = entry.hints[platform],
                        available = platform in entry.platforms,
                    )
                },
            )
        },
        players = CatalogEntries.MEDIA_PLAYERS,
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

    /** Unknown ids, other-platform-only entries and bad parameters are refused with a user-facing reason. */
    override fun build(entryId: String, params: ActionParams, context: CatalogContext): CatalogBuild {
        val entry = CatalogEntries.BY_ID[entryId] ?: return CatalogBuild.Refused("That action is not in the list.")
        if (context.platform !in entry.platforms) return CatalogBuild.Refused("“${entry.name}” is not available on ${platformName(context.platform)}.")
        val checked = ActionParamsCheck.check(params) ?: return CatalogBuild.Refused("That action’s settings were not understood.")
        return entry.build(checked, context)
    }

    override fun describe(action: JsonObject, platform: Platform): ActionSummary = ActionDescriptions.describe(action, platform)

    override fun keySteps(config: ProfileConfig, keyId: String, gesture: KeyGesture, platform: Platform): KeyStepsResult =
        MultiSteps.loadKeySteps(config, keyId, gesture, platform)

    override fun assembleSteps(
        config: ProfileConfig,
        keyId: String?,
        gesture: KeyGesture,
        steps: List<StepRequest>,
        delayMs: Int,
        context: CatalogContext,
    ): StepsBuild {
        val current = if (keyId == null) {
            emptyList()
        } else {
            val key = config.findKey(keyId) ?: return StepsBuild.Refused("That key no longer exists.")
            MultiSteps.stepsOf(MultiSteps.gestureAction(key, gesture), context.platform).steps
        }
        return MultiSteps.assembleSteps(steps, delayMs, current, { id, params -> build(id, params, context) }, context)
    }

    override fun describeStep(request: StepRequest, context: CatalogContext): StepDescription =
        MultiSteps.describeStep(request, { id, params -> build(id, params, context) }, context)

    /** Entry ids in catalogue order (action-catalog.ts `CATALOG_ENTRY_IDS`). */
    val entryIds: List<String> get() = CatalogEntries.ENTRIES.map { it.id }

    /** Where [entryId] works (action-catalog.ts `catalogEntryPlatforms`), or null for an unknown id. */
    fun entryPlatforms(entryId: String): Set<Platform>? = CatalogEntries.BY_ID[entryId]?.platforms

    private fun platformName(platform: Platform): String = when (platform) {
        Platform.Mac -> "macOS"
        Platform.Windows -> "Windows"
        Platform.Unsupported -> "this computer"
    }
}
