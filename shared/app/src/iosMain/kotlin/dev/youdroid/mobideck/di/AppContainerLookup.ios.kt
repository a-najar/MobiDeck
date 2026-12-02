package dev.youdroid.mobideck.di

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.CreationExtras

internal actual fun CreationExtras.appContainer(): AppContainer = IosAppContainer.instance

@Composable
internal actual fun currentAppContainer(): AppContainer = IosAppContainer.instance
