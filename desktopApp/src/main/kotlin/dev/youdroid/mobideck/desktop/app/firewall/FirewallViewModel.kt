package dev.youdroid.mobideck.desktop.app.firewall

import dev.youdroid.mobideck.desktop.server.firewall.Firewall
import dev.youdroid.mobideck.desktop.server.firewall.FirewallChange
import dev.youdroid.mobideck.desktop.server.firewall.FirewallRemoval
import dev.youdroid.mobideck.desktop.server.firewall.FirewallRule
import dev.youdroid.mobideck.desktop.server.firewall.FirewallStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** How a firewall message reads (the banner's / card's tone). */
enum class FirewallTone { Success, Info, Error }

data class FirewallMessage(val text: String, val tone: FirewallTone)

/**
 * The firewall's state for the first-run prompt and the Settings row (phase 7 WIN-PACKAGING).
 * [status] null = not checked yet.
 */
data class FirewallUiState(
    val rule: FirewallRule? = null,
    val status: FirewallStatus? = null,
    /** The first-run prompt above the screens ("Allow phones on this network" / "Not now"). */
    val promptVisible: Boolean = false,
    /** A check or the elevated change is running. */
    val working: Boolean = false,
    /** The prompt's outcome, shown in its place until "Got it". */
    val bannerMessage: FirewallMessage? = null,
    /** The Settings row's last outcome. */
    val settingsMessage: FirewallMessage? = null,
) {
    /** The Settings row exists only where a rule matters (Windows, packaged, firewall on). */
    val showInSettings: Boolean get() = rule != null && status != null && status !is FirewallStatus.NotNeeded

    val bannerVisible: Boolean get() = promptVisible || bannerMessage != null

    /** "Allow…" is offered (prompt and Settings row). */
    val canAllow: Boolean get() = status == FirewallStatus.Missing && !working

    /** "Remove…" is offered (Settings row): the change "Allow" made can be taken back (phase 7 review). */
    val canRemove: Boolean get() = status == FirewallStatus.Allowed && !working
}

/**
 * First-run firewall check and the elevated change on consent. Intents: [check] (once at start: the
 * prompt shows when the rule is [FirewallStatus.Missing] and this rule's prompt was never answered),
 * [refresh] (Settings shown: re-checks, never prompts), [allow] (from the prompt or Settings; Windows
 * shows one UAC prompt), [remove] (Settings only; one UAC prompt; also the step before uninstalling,
 * which cannot remove the rule), [notNow], [dismissBanner]. Every port call runs in [scope] (off the UI
 * thread inside the ports); state is one [StateFlow].
 */
class FirewallViewModel(
    private val firewall: Firewall,
    private val rule: FirewallRule?,
    private val prompts: FirewallPrompts,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow(FirewallUiState(rule = rule))
    val state: StateFlow<FirewallUiState> = mutableState.asStateFlow()

    fun check() {
        val rule = rule ?: return
        scope.launch {
            val status = runCheck(rule)
            val prompt = status == FirewallStatus.Missing && !prompts.answered(rule.name)
            mutableState.update { it.copy(promptVisible = prompt) }
        }
    }

    fun refresh() {
        val rule = rule ?: return
        if (mutableState.value.working) return
        scope.launch { runCheck(rule) }
    }

    fun allow(fromPrompt: Boolean = false) {
        val rule = rule ?: return
        if (mutableState.value.working) return
        mutableState.update { it.copy(working = true, settingsMessage = null) }
        scope.launch {
            val change = firewall.allow(rule)
            prompts.remember(rule.name)
            val message = allowOutcome(change, rule)
            mutableState.update { current ->
                current.copy(
                    working = false,
                    promptVisible = false,
                    status = if (change == FirewallChange.Added) FirewallStatus.Allowed else current.status,
                    bannerMessage = message.takeIf { fromPrompt },
                    settingsMessage = message.takeIf { !fromPrompt },
                )
            }
        }
    }

    /** Takes the rule back (Settings); the outcome shows in the Settings row, the prompt never comes back. */
    fun remove() {
        val rule = rule ?: return
        if (mutableState.value.working) return
        mutableState.update { it.copy(working = true, settingsMessage = null) }
        scope.launch {
            val removal = firewall.remove(rule)
            val status = if (removal == FirewallRemoval.Removed) firewall.status(rule) else null
            mutableState.update { current ->
                current.copy(working = false, status = status ?: current.status, settingsMessage = removeOutcome(removal, rule))
            }
        }
    }

    /** "Not now": the prompt goes and does not come back for this rule (Settings still offers it). */
    fun notNow() {
        val rule = rule ?: return
        mutableState.update { it.copy(promptVisible = false) }
        scope.launch { prompts.remember(rule.name) }
    }

    fun dismissBanner() = mutableState.update { it.copy(bannerMessage = null) }

    private suspend fun runCheck(rule: FirewallRule): FirewallStatus {
        mutableState.update { it.copy(working = true) }
        val status = firewall.status(rule)
        mutableState.update { it.copy(status = status, working = false) }
        return status
    }
}
