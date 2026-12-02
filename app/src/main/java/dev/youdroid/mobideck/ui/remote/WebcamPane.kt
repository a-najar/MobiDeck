package dev.youdroid.mobideck.ui.remote

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.youdroid.mobideck.R
import dev.youdroid.mobideck.designsystem.component.DeckButton
import dev.youdroid.mobideck.designsystem.component.DeckButtonVariant
import dev.youdroid.mobideck.designsystem.component.DeckIcon
import dev.youdroid.mobideck.designsystem.component.DeckIconButton
import dev.youdroid.mobideck.designsystem.component.DeckText
import dev.youdroid.mobideck.designsystem.icon.deckSymbol
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.CameraDemand
import dev.youdroid.mobideck.domain.remote.CameraFacing
import dev.youdroid.mobideck.domain.remote.ConnectionState
import dev.youdroid.mobideck.domain.remote.ServerFeatures
import dev.youdroid.mobideck.domain.remote.WebcamPhase

/** True when the desktop relays this phone's camera to the Mac (PROTOCOL.md v1.5). */
internal val RemoteDeckUiState.canUseWebcam: Boolean
    get() = connection is ConnectionState.Connected && ServerFeatures.CAMERA in serverFeatures

/**
 * Whether Webcam mode fills the deck area. Plain UI state like [TrackpadMode]: it survives
 * rotation, hides while the desktop doesn't offer `camera` (e.g. reconnecting) and comes back after.
 */
@Stable
class WebcamMode internal constructor(val available: Boolean, private val open: MutableState<Boolean>) {
    val isOpen: Boolean get() = available && open.value

    fun open() {
        open.value = true
    }

    fun close() {
        open.value = false
    }
}

@Composable
internal fun rememberWebcamMode(state: RemoteDeckUiState): WebcamMode {
    val open = rememberSaveable { mutableStateOf(false) }
    val available = state.canUseWebcam
    return remember(available, open) { WebcamMode(available, open) }
}

/** The rail's entry point; only there when the desktop offers the camera relay. */
@Composable
internal fun WebcamRailButton(mode: WebcamMode, onOpen: () -> Unit) {
    if (!mode.available) return
    val icon = deckSymbol(if (mode.isOpen) "grid" else "camera") ?: return
    DeckIconButton(
        icon,
        stringResource(if (mode.isOpen) R.string.webcam_close else R.string.webcam_open),
        onClick = {
            if (mode.isOpen) {
                mode.close()
            } else {
                onOpen()
                mode.open()
            }
        },
    )
}

/**
 * Platform glue for Webcam mode: the ViewModel, the camera permission (asked here, with an
 * explanation, never at launch) and the live camera. [WebcamPane] stays a function of state.
 */
@Composable
internal fun WebcamRoute(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: WebcamViewModel = viewModel(factory = WebcamViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.onPermissionChanged(granted)
        denied = !granted
    }
    // The permission may be granted in Settings while we're away.
    LifecycleResumeEffect(Unit) {
        viewModel.onPermissionChanged(hasCameraPermission(context))
        onPauseOrDispose { }
    }
    // Leaving the mode (Back, the rail, a disconnect) always stops the stream and frees the camera.
    DisposableEffect(viewModel) {
        viewModel.onOpen()
        onDispose { viewModel.onClose() }
    }
    val actions = WebcamActions(
        onClose = onClose,
        onFlip = viewModel::onFlipCamera,
        onStop = viewModel::onPause,
        onResume = viewModel::onResume,
        onAllowCamera = { launcher.launch(Manifest.permission.CAMERA) },
        onOpenSettings = { context.openAppDetailsSettings() },
    )
    WebcamPane(state, permissionDenied = denied, actions = actions, modifier = modifier) { cameraModifier ->
        val phase = state.phase as? WebcamPhase.Streaming ?: return@WebcamPane
        val gate = remember(phase.demand) { viewModel.frameGate(phase.demand) }
        WebcamCameraView(state.facing, phase.demand, gate, viewModel::onCameraFailed, cameraModifier)
    }
}

/** Webcam mode intents. */
@Immutable
class WebcamActions(
    val onClose: () -> Unit,
    val onFlip: () -> Unit,
    val onStop: () -> Unit,
    val onResume: () -> Unit,
    val onAllowCamera: () -> Unit,
    val onOpenSettings: () -> Unit,
) {
    companion object {
        val None = WebcamActions({}, {}, {}, {}, {}, {})
    }
}

/**
 * Webcam mode: fills the deck area (the rail stays). A live preview while streaming, otherwise one
 * calm message saying what it's waiting for; a status line and Stop / Resume underneath.
 * [camera] draws the live camera; it is composed only while [WebcamUiState.isStreaming].
 */
@Composable
internal fun WebcamPane(
    state: WebcamUiState,
    permissionDenied: Boolean,
    actions: WebcamActions,
    modifier: Modifier = Modifier,
    camera: @Composable (Modifier) -> Unit,
) {
    BackHandler(onBack = actions.onClose)
    val spacing = DeckTheme.spacing
    val shape = DeckTheme.shapes.large
    Column(modifier.padding(spacing.sm), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
        WebcamHeader(state.facing, actions)
        Box(
            Modifier.weight(1f).fillMaxWidth().background(DeckTheme.colors.surfaceRaised, shape),
            contentAlignment = Alignment.Center,
        ) {
            if (state.isStreaming) {
                camera(Modifier.fillMaxSize().clip(shape))
            } else {
                WebcamMessage(state, permissionDenied, actions)
            }
        }
        WebcamFooter(state, actions)
    }
}

@Composable
private fun WebcamHeader(facing: CameraFacing, actions: WebcamActions) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        deckSymbol("back")?.let { DeckIconButton(it, stringResource(R.string.webcam_close), onClick = actions.onClose) }
        DeckText(
            stringResource(R.string.webcam_title),
            modifier = Modifier.weight(1f).padding(horizontal = DeckTheme.spacing.sm),
            style = DeckTheme.typography.heading,
            maxLines = 1,
        )
        deckSymbol("repeat")?.let {
            val description = stringResource(if (facing == CameraFacing.Back) R.string.webcam_flip_to_front else R.string.webcam_flip_to_back)
            DeckIconButton(it, description, onClick = actions.onFlip)
        }
    }
}

@Composable
private fun WebcamMessage(state: WebcamUiState, permissionDenied: Boolean, actions: WebcamActions) {
    val spacing = DeckTheme.spacing
    val muted = state.phase is WebcamPhase.Paused || state.cameraFailed || state.phase is WebcamPhase.Unavailable
    Column(
        Modifier.widthIn(max = DeckTheme.sizes.contentMaxWidth).padding(spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.md),
    ) {
        deckSymbol(if (muted) "camera-off" else "camera")?.let {
            DeckIcon(it, contentDescription = null, tint = DeckTheme.colors.textMuted, size = DeckTheme.sizes.swatchIcon)
        }
        DeckText(
            stringResource(webcamHint(state, permissionDenied)),
            color = DeckTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        if (state.phase is WebcamPhase.NeedsPermission) {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                if (permissionDenied) {
                    DeckButton(stringResource(R.string.webcam_permission_settings), onClick = actions.onOpenSettings, variant = DeckButtonVariant.Ghost)
                }
                DeckButton(stringResource(R.string.webcam_permission_allow), onClick = actions.onAllowCamera)
            }
        }
    }
}

private fun webcamHint(state: WebcamUiState, permissionDenied: Boolean): Int = when {
    state.phase is WebcamPhase.Unavailable -> R.string.webcam_unavailable_hint
    state.phase is WebcamPhase.NeedsPermission ->
        if (permissionDenied) R.string.webcam_permission_denied else R.string.webcam_permission_explanation
    state.phase is WebcamPhase.Paused -> R.string.webcam_paused_hint
    state.cameraFailed -> R.string.webcam_failed_hint
    else -> R.string.webcam_waiting_hint
}

@Composable
private fun WebcamFooter(state: WebcamUiState, actions: WebcamActions) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = DeckTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm),
    ) {
        DeckText(
            webcamStatus(state),
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            color = DeckTheme.colors.textSecondary,
            maxLines = 2,
        )
        when {
            state.phase is WebcamPhase.Paused || state.cameraFailed ->
                DeckButton(stringResource(R.string.webcam_resume), onClick = actions.onResume)
            state.phase is WebcamPhase.Streaming || state.phase is WebcamPhase.Waiting ->
                DeckButton(stringResource(R.string.webcam_stop), onClick = actions.onStop, variant = DeckButtonVariant.Secondary)
            else -> Unit
        }
    }
}

@Composable
private fun webcamStatus(state: WebcamUiState): String = when {
    state.phase is WebcamPhase.Unavailable -> stringResource(R.string.webcam_status_unavailable)
    state.phase is WebcamPhase.NeedsPermission -> stringResource(R.string.webcam_status_permission)
    state.phase is WebcamPhase.Paused -> stringResource(R.string.webcam_status_paused)
    state.phase is WebcamPhase.Waiting -> stringResource(R.string.webcam_status_waiting)
    state.cameraFailed -> stringResource(R.string.webcam_status_failed)
    else -> stringResource(R.string.webcam_status_streaming, state.serverName.orEmpty(), state.framesPerSecond)
}

private fun hasCameraPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

private fun Context.openAppDetailsSettings() {
    startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

@Preview(widthDp = 800, heightDp = 400)
@Composable
private fun WebcamWaitingPreview() = DeckTheme {
    WebcamPane(WebcamUiState(phase = WebcamPhase.Waiting, serverName = "Studio Mac"), permissionDenied = false, actions = WebcamActions.None) {}
}

@Preview(widthDp = 800, heightDp = 400)
@Composable
private fun WebcamStreamingPreview() = DeckTheme {
    val streaming = WebcamUiState(phase = WebcamPhase.Streaming(CameraDemand.NONE.copy(want = true)), serverName = "Studio Mac", framesPerSecond = 30)
    WebcamPane(streaming, permissionDenied = false, actions = WebcamActions.None) { Box(it.background(DeckTheme.colors.surfaceHigh)) }
}

@Preview(widthDp = 800, heightDp = 400)
@Composable
private fun WebcamPermissionPreview() = DeckTheme {
    WebcamPane(WebcamUiState(phase = WebcamPhase.NeedsPermission), permissionDenied = true, actions = WebcamActions.None) {}
}
