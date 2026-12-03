package dev.youdroid.mobideck.desktop.server.windows

import dev.youdroid.mobideck.desktop.server.input.SpawnSpec

/**
 * Remote input on Windows (remote-input/windows-helper.ts): one long-running PowerShell helper reads
 * one command per stdin line (`m dx dy`, `s dx dy`, `b l|r|m d|u`, `k <vk> <mods>`, `t <base64>`,
 * `p` ping; `InputCommands.encode` with `Platform.Windows`) and posts it with `SendInput`, answering `ok` /
 * `err …` per line. Nothing from the phone reaches the script: text is Base64 on stdin. With
 * [dryRun] (`MD_INPUT_DRY_RUN=1`) the helper builds every event and posts none.
 */
object WindowsInput {
    fun spawnSpec(dryRun: Boolean): SpawnSpec {
        val command = PowerShell.command(WindowsScripts.INPUT_HELPER, if (dryRun) mapOf("MD_INPUT_DRY_RUN" to "1") else emptyMap())
        return SpawnSpec(command.file, command.args, command.env)
    }
}
