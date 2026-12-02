package dev.youdroid.mobideck.ui.remote

import dev.youdroid.mobideck.ui.platform.DeckBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import org.jetbrains.compose.resources.stringResource
import dev.youdroid.mobideck.resources.*
import dev.youdroid.mobideck.designsystem.component.DeckFolderBar
import dev.youdroid.mobideck.designsystem.theme.DeckTheme
import dev.youdroid.mobideck.domain.remote.DeckLocation
import dev.youdroid.mobideck.domain.remote.DeckNavigation
import dev.youdroid.mobideck.domain.remote.RemotePage
import dev.youdroid.mobideck.domain.remote.RemoteProfile

/**
 * v1.4 folders on the deck: shows the swipe pages ([pager]) or, while a folder is open, that
 * folder's keys ([folderGrid]) under a [DeckFolderBar]. Opening a folder zooms in, leaving zooms
 * out; system Back leaves the innermost folder. A folder page without a Back key gets one in slot 0
 * when that slot is free ([DeckNavigation.withWayOut]). Also reports whether a finger is on the
 * deck, so a follow-app hint never yanks the page from under a held key.
 */
@Composable
internal fun FolderAwareDeck(
    state: RemoteDeckUiState,
    profile: RemoteProfile,
    actions: RemoteDeckActions,
    pager: @Composable () -> Unit,
    folderGrid: @Composable (RemotePage) -> Unit,
) {
    val location = DeckLocation(state.pageIndex, state.folderStack)
    val openStack = if (DeckNavigation.currentFolder(profile, location) != null) state.folderStack else emptyList()
    DeckBackHandler(enabled = openStack.isNotEmpty()) { actions.onFolderBack() }
    val backLabel = stringResource(Res.string.remote_folder_back)
    val motion = DeckTheme.motion
    val onTouch by rememberUpdatedState(actions.onDeckTouchChange)
    // Leaving the deck mid-touch must not leave "a key is held" stuck on.
    DisposableEffect(Unit) { onDispose { onTouch(false) } }
    AnimatedContent(
        targetState = openStack,
        contentKey = { it.lastOrNull() },
        transitionSpec = {
            // Deeper → the folder grows in from the key grid; shallower → it shrinks away.
            val opening = targetState.size > initialState.size
            val enter = fadeIn(tween(motion.contentDurationMs)) + scaleIn(tween(motion.contentDurationMs), initialScale = if (opening) motion.pageAwayScale else 1f / motion.pageAwayScale)
            val exit = fadeOut(tween(motion.contentDurationMs / 2)) + scaleOut(tween(motion.contentDurationMs), targetScale = if (opening) 1f / motion.pageAwayScale else motion.pageAwayScale)
            enter.togetherWith(exit)
        },
        modifier = Modifier.fillMaxSize().reportDeckTouch { onTouch(it) },
        label = "folder",
    ) { stack ->
        val page = stack.lastOrNull()?.let(profile::pageById)
        if (page == null) {
            pager()
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(DeckTheme.spacing.sm)) {
                DeckFolderBar(
                    path = DeckNavigation.breadcrumb(profile, DeckLocation(state.pageIndex, stack)),
                    backDescription = stringResource(Res.string.remote_folder_leave),
                    onBack = actions.onFolderBack,
                )
                Box(Modifier.weight(1f).fillMaxWidth()) { folderGrid(DeckNavigation.withWayOut(page, backLabel)) }
            }
        }
    }
}

/**
 * Reports `true` while any finger is down inside this element and `false` once all are up. Watches
 * the Initial pass without consuming, so keys and the pager still get every event.
 */
private fun Modifier.reportDeckTouch(onTouchChange: (Boolean) -> Unit): Modifier = this.then(
    Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            var touching = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val now = event.changes.any { it.pressed }
                if (now != touching) {
                    touching = now
                    onTouchChange(now)
                }
            }
        }
    },
)
