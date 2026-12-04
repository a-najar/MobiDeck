package dev.youdroid.mobideck.architecture

/**
 * Known, TEMPORARY exceptions to the architecture rules. Each entry names the rule, the file, the exact
 * import and why it is tolerated for now. Do not add entries to make a new change pass: fix the code.
 * An entry that no longer matches a violation fails the build (`allow-list has no stale entries`), so
 * remove it in the change that fixes the code.
 */
object AllowList {
    data class Entry(val rule: String, val path: String, val import: String, val why: String)

    val entries: List<Entry> = listOf(
        // TEMPORARY. The domain parses `mobideck://pair` links with the protocol's parser. The parsing belongs
        // to data (like RemoteProtocolMapping), or the domain should own a pure parser of its own.
        Entry(
            rule = Rules.DOMAIN_NO_PROTOCOL,
            path = "shared/core/src/commonMain/kotlin/dev/youdroid/mobideck/domain/remote/PairingLink.kt",
            import = "dev.youdroid.mobideck.protocol.parsePairingUri",
            why = "domain reuses the protocol's pairing-link parser",
        ),
        // TEMPORARY. The desktop webcam preview state carries a Compose ImageBitmap. The view model should expose
        // the frame bytes (or a domain frame type) and the screen should decode them.
        Entry(
            rule = Rules.DESKTOP_VM_NO_UI,
            path = "desktopApp/src/main/kotlin/dev/youdroid/mobideck/desktop/app/webcam/WebcamViewModel.kt",
            import = "androidx.compose.ui.graphics.ImageBitmap",
            why = "the webcam preview frame is a Compose ImageBitmap in the view model state",
        ),
    )

    fun allows(violation: Violation): Boolean =
        entries.any { it.rule == violation.rule && it.path == violation.path && it.import == violation.import }
}
