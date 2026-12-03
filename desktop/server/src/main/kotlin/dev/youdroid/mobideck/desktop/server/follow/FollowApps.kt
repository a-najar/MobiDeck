package dev.youdroid.mobideck.desktop.server.follow

import dev.youdroid.mobideck.desktop.server.deck.ProfileConfig
import dev.youdroid.mobideck.desktop.server.storage.ValidationError
import dev.youdroid.mobideck.desktop.server.storage.booleanValue
import dev.youdroid.mobideck.desktop.server.storage.stringValue
import dev.youdroid.mobideck.desktop.server.strip.appKeyMatches
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

// v1.4 follow-the-frontmost-app: the `followApps` block of profile.json — types and PURE validation.
// Reference: desktop-companion/src/follow/config.ts.

object FollowLimits {
    const val MAX_APPS = 100
    const val MAX_MATCH = 256
}

data class FollowAppEntry(
    /** App name, macOS bundle id, or Windows exe name — matched case-insensitively (like touchStrip.apps). */
    val match: String,
    val page: String,
)

data class FollowAppsConfig(
    /** Default true. The phone can still opt out on its side. */
    val enabled: Boolean = true,
    val apps: List<FollowAppEntry> = emptyList(),
    /** Page to show for apps that have no entry; null → stay on the current page. */
    val defaultPage: String? = null,
)

private val CONTROL_CHARS = Regex("[\\u0000-\\u001f\\u007f]")

/** [pageIds]: every page id of the profile (hidden folder pages are valid targets too). */
fun validateFollowApps(value: JsonElement, path: String, pageIds: Set<String>, errors: MutableList<ValidationError>): FollowAppsConfig? {
    val before = errors.size
    if (value !is JsonObject) {
        errors += ValidationError(path, "must be an object like { \"apps\": [ { \"match\": \"Safari\", \"page\": \"browser\" } ] }")
        return null
    }
    val enabledRaw = value["enabled"]?.takeUnless { it is JsonNull }
    val enabled = if (enabledRaw == null) true else enabledRaw.booleanValue()
    if (enabled == null) errors += ValidationError("$path.enabled", "must be true or false")

    val appsRaw = value["apps"]?.takeUnless { it is JsonNull } ?: JsonArray(emptyList())
    val apps = mutableListOf<FollowAppEntry>()
    if (appsRaw !is JsonArray || appsRaw.size > FollowLimits.MAX_APPS) {
        errors += ValidationError("$path.apps", "must be an array of at most ${FollowLimits.MAX_APPS} entries")
    } else {
        val seen = mutableSetOf<String>()
        appsRaw.forEachIndexed { i, entry ->
            val at = "$path.apps[$i]"
            if (entry !is JsonObject) {
                errors += ValidationError(at, "must be an object { \"match\": \"...\", \"page\": \"...\" }")
                return@forEachIndexed
            }
            val match = entry["match"]?.stringValue()
            when {
                match == null || match.isBlank() || match.length > FollowLimits.MAX_MATCH || CONTROL_CHARS.containsMatchIn(match) ->
                    errors += ValidationError("$at.match", "must be a non-empty string of at most ${FollowLimits.MAX_MATCH} chars")
                !seen.add(match.lowercase(Locale.ROOT)) -> errors += ValidationError("$at.match", "duplicate app \"$match\"")
            }
            val page = entry["page"]?.stringValue()
            if (page == null || page !in pageIds) errors += ValidationError("$at.page", "must be the id of a page of this profile")
            if (match != null && page != null) apps += FollowAppEntry(match, page)
        }
    }

    val defaultRaw = value["defaultPage"]
    val defaultPage = defaultRaw?.stringValue()
    if (defaultRaw != null && (defaultPage == null || defaultPage !in pageIds)) {
        errors += ValidationError("$path.defaultPage", "must be the id of a page of this profile")
    }
    if (errors.size != before) return null
    return FollowAppsConfig(enabled!!, apps, defaultPage)
}

/** The typed `followApps` block of an already-validated profile, or null when it has none. */
fun followAppsOf(config: ProfileConfig): FollowAppsConfig? {
    val raw = config.followApps ?: return null
    return validateFollowApps(raw, "followApps", config.pages.map { it.id }.toSet(), mutableListOf())
}

/** The page [app] maps to under [follow], or null (stay on the current page). First matching entry wins. PURE. */
fun pageForApp(follow: FollowAppsConfig?, app: FrontmostAppInfo): String? {
    if (follow == null || !follow.enabled) return null
    return follow.apps.firstOrNull { appKeyMatches(app, it.match) }?.page ?: follow.defaultPage
}
