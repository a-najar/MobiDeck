package dev.youdroid.mobideck.desktop.server.camera

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Phase 6 (SIGNING-EXTENSION implements it): the "MobiDeck Camera" system extension embedded in the
// packaged app (`Contents/Library/SystemExtensions/*.systemextension`, from mac-camera/) and its
// activation. macOS only lets the app that contains the extension submit the request
// (`OSSystemExtensionRequest.activationRequest`), and the user approves it once in System Settings.
// The Webcam card shows the state and offers "Install" / "Open System Settings".

/** Where the embedded Camera Extension is, as the Webcam card shows it. */
sealed interface SystemExtensionStatus {
    /** Not offered here: not macOS, or not running from the app bundle (a development run). [reason] is user-facing. */
    data class Unsupported(val reason: String) : SystemExtensionStatus

    /** Not checked yet. */
    data object Unknown : SystemExtensionStatus

    /** The bundle carries the extension but macOS has not activated it. */
    data object NotInstalled : SystemExtensionStatus

    /** An activation request is in flight. */
    data object Activating : SystemExtensionStatus

    /** Submitted; waiting for the user in System Settings › General › Login Items & Extensions › Camera Extensions. */
    data object NeedsApproval : SystemExtensionStatus

    /** Activated and enabled: "MobiDeck Camera" is a camera in every app. */
    data object Active : SystemExtensionStatus

    /** A replacement is staged; it takes effect after a restart (`OSSystemExtensionRequest` `.willCompleteAfterReboot`). */
    data object RestartRequired : SystemExtensionStatus

    /** The request or the check failed; [message] is user-facing. */
    data class Failed(val message: String) : SystemExtensionStatus
}

/**
 * OS edge: activates the embedded Camera Extension. Every call is non-blocking for the caller (the
 * implementation runs its helper / native call on IO). Tests and dev runs use the fake
 * (`FakeSystemExtensionActivator`); an agent run never submits a real request nor opens System Settings.
 */
interface SystemExtensionActivator {
    val status: StateFlow<SystemExtensionStatus>

    /** Re-reads the state (the user may have approved it meanwhile). */
    suspend fun refresh()

    /** Submits the activation request; [status] goes Activating → NeedsApproval / Active / Failed. */
    suspend fun activate()

    /** Opens the System Settings pane where the user approves camera extensions. */
    suspend fun openApprovalSettings()
}

/** No extension here (development runs, tests, other platforms): always [SystemExtensionStatus.Unsupported]. */
class NoSystemExtensionActivator(
    reason: String = "The MobiDeck Camera extension comes with the installed app.",
) : SystemExtensionActivator {
    private val mutableStatus = MutableStateFlow<SystemExtensionStatus>(SystemExtensionStatus.Unsupported(reason))
    override val status: StateFlow<SystemExtensionStatus> = mutableStatus.asStateFlow()

    override suspend fun refresh() = Unit

    override suspend fun activate() = Unit

    override suspend fun openApprovalSettings() = Unit
}
