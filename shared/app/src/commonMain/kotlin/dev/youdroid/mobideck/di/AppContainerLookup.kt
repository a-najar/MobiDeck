package dev.youdroid.mobideck.di

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.CreationExtras

/**
 * The process-wide [AppContainer] for a ViewModel factory. Android: the `Application`
 * (an [AppContainerOwner], found through `APPLICATION_KEY`); iOS: `IosAppContainer`.
 */
internal expect fun CreationExtras.appContainer(): AppContainer

/** The process-wide [AppContainer] from inside composition (same instance as [appContainer]). */
@Composable
internal expect fun currentAppContainer(): AppContainer
