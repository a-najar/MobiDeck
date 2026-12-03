package dev.youdroid.mobideck.desktop.server.fakes

import dev.youdroid.mobideck.desktop.server.camera.SystemExtensionActivator
import dev.youdroid.mobideck.desktop.server.camera.SystemExtensionStatus
import kotlinx.coroutines.flow.MutableStateFlow

// Phase 6 fakes (packaging, signing, login item). FOUNDATION's section first; each agent appends its
// own under a `// ---- <AGENT> ----` header.

/**
 * Dry-run [SystemExtensionActivator]: never submits a request nor opens System Settings.
 * [activate] moves to [afterActivate] (NeedsApproval by default, like a first install); [approve]
 * is the user switching it on in System Settings, seen at the next [refresh].
 */
class FakeSystemExtensionActivator(
    initial: SystemExtensionStatus = SystemExtensionStatus.NotInstalled,
    var afterActivate: SystemExtensionStatus = SystemExtensionStatus.NeedsApproval,
) : SystemExtensionActivator {
    override val status = MutableStateFlow(initial)

    var activations = 0
        private set
    var refreshes = 0
        private set
    var approvalSettingsOpened = 0
        private set

    private var approved = false

    /** The user approved the extension in System Settings; [refresh] then reports Active. */
    fun approve() {
        approved = true
    }

    override suspend fun refresh() {
        refreshes++
        if (approved) status.value = SystemExtensionStatus.Active
    }

    override suspend fun activate() {
        activations++
        status.value = if (approved) SystemExtensionStatus.Active else afterActivate
    }

    override suspend fun openApprovalSettings() {
        approvalSettingsOpened++
    }
}

// ---- FOUNDATION end ----

// ---- SIGNING-EXTENSION ----

/**
 * Stands in for `mobideck-sysext` (and `open`) behind [dev.youdroid.mobideck.desktop.server.settings.ShortCommand]:
 * answers by the argv's last word ("status", "activate", or the System Settings URL) from [answers],
 * records every argv in [ran]. Nothing is launched.
 */
class ScriptedHelperCommand(
    val answers: MutableMap<String, String?> = mutableMapOf(),
) : dev.youdroid.mobideck.desktop.server.settings.ShortCommand {
    val ran = mutableListOf<List<String>>()

    override fun run(argv: List<String>): String? {
        ran += argv
        return answers[argv.last()]
    }
}

// ---- LOGIN-SWITCH ----

/** In-memory [dev.youdroid.mobideck.desktop.server.migration.MigrationNotes]: [note] until [dismiss]. */
class FakeMigrationNotes(
    var note: dev.youdroid.mobideck.desktop.server.migration.MigrationNote? = null,
) : dev.youdroid.mobideck.desktop.server.migration.MigrationNotes {
    var firstRunRecords = 0
        private set
    var dismissals = 0
        private set

    override suspend fun recordFirstRun() {
        firstRunRecords++
    }

    override suspend fun pending() = note

    override suspend fun dismiss() {
        dismissals++
        note = null
    }
}

// ---- LOGIN-SWITCH end ----
