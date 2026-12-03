package dev.youdroid.mobideck.desktop.server.apps

import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One directory entry; [isDirectory] follows symlinks (a broken link is not a directory). */
data class DirEntry(val name: String, val isDirectory: Boolean)

/** The filesystem as discovery needs it; injected so discovery is tested with a fake tree. */
interface DiscoveryFs {
    /** Entries of [dir]; empty when it doesn't exist or can't be read. */
    fun list(dir: String): List<DirEntry>

    /** File contents; null when it can't be read. */
    fun read(path: String): ByteArray?
}

/** Converts a binary plist to JSON text (macOS: `plutil -convert json -o - <file>`); null on failure. */
fun interface PlistToJson {
    fun convert(path: String): String?
}

/**
 * Installed-application discovery for the editor's app picker. Reference:
 * desktop-companion/src/apps/installed-apps.ts (same folders, names and ordering).
 *
 * macOS: `.app` bundles in the usual Applications folders, one level deep plus one nested folder
 * (e.g. /Applications/Adobe X/X.app), named from Info.plist. Windows: Start Menu `.lnk` shortcuts
 * (recursive), without uninstallers and help links.
 */
object AppDiscovery {
    private const val MAC_CONCURRENCY = 8
    private const val WINDOWS_MAX_DEPTH = 6
    private const val PLIST_HEAD = 8

    // Zero-width / bidi marks some apps put in their names (WhatsApp's is "‎WhatsApp").
    private val INVISIBLE = Regex("[\\u0000-\\u001f\\u007f\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u2064\\ufeff]")
    private val WHITESPACE = Regex("\\s+")
    private val ENTITY = Regex("&(#x[0-9a-f]+|#\\d+|amp|lt|gt|quot|apos);", RegexOption.IGNORE_CASE)
    private val WINDOWS_SKIP = Regex(
        "^(uninstall|remove)\\b|\\b(uninstall|uninstaller|help|readme|read me|documentation|release notes|license|website)$",
        RegexOption.IGNORE_CASE,
    )
    private val NAME_KEYS = listOf("CFBundleDisplayName", "CFBundleName")

    fun macAppDirs(homeDir: String): List<String> =
        listOf("/Applications", "/Applications/Utilities", "/System/Applications", "/System/Applications/Utilities", join("/", homeDir, "Applications"))

    fun cleanName(raw: String): String = raw.replace(INVISIBLE, "").replace(WHITESPACE, " ").trim()

    private fun decodeXmlEntities(text: String): String = ENTITY.replace(text) { match ->
        val entity = match.groupValues[1].lowercase(Locale.ROOT)
        when (entity) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                val code = if (entity.startsWith("#x")) entity.drop(2).toIntOrNull(16) else entity.drop(1).toIntOrNull()
                if (code != null && code in 1..0x10ffff) String(Character.toChars(code)) else match.value
            }
        }
    }

    /** CFBundleDisplayName, else CFBundleName, from an XML Info.plist. PURE. */
    fun bundleNameFromXmlPlist(xml: String): String? = NAME_KEYS.firstNotNullOfOrNull { key ->
        Regex("<key>$key</key>\\s*<string>([^<]*)</string>").find(xml)?.groupValues?.get(1)
            ?.let { cleanName(decodeXmlEntities(it)) }?.takeIf { it.isNotEmpty() }
    }

    /** Same, from `plutil -convert json` output. PURE. */
    fun bundleNameFromJsonPlist(json: String): String? {
        val info = try {
            Json.parseToJsonElement(json) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        return NAME_KEYS.firstNotNullOfOrNull { key ->
            (info[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::cleanName)?.takeIf { it.isNotEmpty() }
        }
    }

    private fun findBundles(fs: DiscoveryFs, roots: List<String>): List<String> {
        val found = LinkedHashSet<String>()
        for (root in roots) {
            for (entry in fs.list(root)) {
                if (!entry.isDirectory || entry.name.startsWith(".")) continue
                val full = join("/", root, entry.name)
                if (entry.name.endsWith(".app")) {
                    found += full
                    continue
                }
                // One nested folder level, e.g. /Applications/Adobe Photoshop 2025/Adobe Photoshop 2025.app.
                for (inner in fs.list(full)) {
                    if (inner.isDirectory && inner.name.endsWith(".app") && !inner.name.startsWith(".")) found += join("/", full, inner.name)
                }
            }
        }
        return found.toList()
    }

    private fun macDisplayName(bundle: String, fs: DiscoveryFs, plistToJson: PlistToJson): String? {
        val plist = join("/", bundle, "Contents", "Info.plist")
        val bytes = fs.read(plist) ?: return null
        val head = String(bytes, 0, minOf(PLIST_HEAD, bytes.size), Charsets.ISO_8859_1)
        if (head.startsWith("bplist")) return plistToJson.convert(plist)?.let(::bundleNameFromJsonPlist)
        return bundleNameFromXmlPlist(String(bytes, Charsets.UTF_8))
    }

    /** Blocking reads run on [Dispatchers.IO], [MAC_CONCURRENCY] bundles at a time. */
    suspend fun discoverMacApps(
        fs: DiscoveryFs,
        homeDir: String,
        plistToJson: PlistToJson,
        roots: List<String> = macAppDirs(homeDir),
    ): List<InstalledApp> = withContext(Dispatchers.IO) {
        val bundles = findBundles(fs, roots)
        val permits = Semaphore(MAC_CONCURRENCY)
        val named = coroutineScope {
            bundles.map { path ->
                async {
                    permits.withPermit { Triple(path, cleanName(baseName(path).removeSuffix(".app")), macDisplayName(path, fs, plistToJson)) }
                }
            }.awaitAll()
        }
        // Two bundles claiming the same display name ("ChatGPT" and "ChatGPT Classic") would be
        // indistinguishable in the picker; those fall back to their (unique) file names.
        val counts = named.mapNotNull { it.third?.lowercase(Locale.ROOT) }.groupingBy { it }.eachCount()
        sortApps(
            named.map { (path, fileName, bundleName) ->
                val unique = bundleName != null && counts[bundleName.lowercase(Locale.ROOT)] == 1
                InstalledApp(name = if (unique) bundleName!! else fileName.ifEmpty { bundleName ?: path }, path = path)
            },
        )
    }

    fun isUsefulShortcut(name: String): Boolean = !WINDOWS_SKIP.containsMatchIn(name.trim())

    fun windowsStartMenuDirs(programData: String?, appData: String?): List<String> =
        listOfNotNull(programData, appData).filter { it.isNotEmpty() }.map { join("\\", it, "Microsoft", "Windows", "Start Menu", "Programs") }

    fun discoverWindowsApps(fs: DiscoveryFs, programData: String?, appData: String?, maxDepth: Int = WINDOWS_MAX_DEPTH): List<InstalledApp> {
        val apps = mutableListOf<InstalledApp>()
        fun walk(dir: String, depth: Int) {
            for (entry in fs.list(dir)) {
                val full = join("\\", dir, entry.name)
                if (entry.isDirectory) {
                    if (depth < maxDepth) walk(full, depth + 1)
                } else if (entry.name.lowercase(Locale.ROOT).endsWith(".lnk")) {
                    val name = cleanName(entry.name.dropLast(4))
                    if (name.isNotEmpty() && isUsefulShortcut(name)) apps += InstalledApp(name, full)
                }
            }
        }
        windowsStartMenuDirs(programData, appData).forEach { walk(it, 0) }
        // The same app often has a shortcut in both Start Menus; keep the first (all-users) one.
        val byName = LinkedHashMap<String, InstalledApp>()
        for (app in apps) byName.putIfAbsent(app.name.lowercase(Locale.ROOT), app)
        return sortApps(byName.values.toList())
    }

    /** Dedupe by path (last one wins, first position kept), then sort case-insensitively by name; path breaks ties. PURE. */
    fun sortApps(apps: List<InstalledApp>): List<InstalledApp> {
        val unique = LinkedHashMap<String, InstalledApp>()
        for (app in apps) unique[app.path] = app
        val collator = Collator.getInstance(Locale.ROOT).apply { strength = Collator.PRIMARY }
        return unique.values.sortedWith { a, b -> collator.compare(a.name, b.name).takeIf { it != 0 } ?: a.path.compareTo(b.path) }
    }

    private fun baseName(path: String): String = path.substringAfterLast('/')

    private fun join(separator: String, first: String, vararg rest: String): String =
        rest.fold(first) { acc, part -> if (acc.endsWith(separator)) acc + part else "$acc$separator$part" }
}
