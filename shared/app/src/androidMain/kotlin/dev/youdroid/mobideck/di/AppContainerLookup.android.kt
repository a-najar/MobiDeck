package dev.youdroid.mobideck.di

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.CreationExtras

internal actual fun CreationExtras.appContainer(): AppContainer =
    (checkNotNull(this[APPLICATION_KEY]) { "No Application in the ViewModel's creation extras" } as AppContainerOwner).container

@Composable
internal actual fun currentAppContainer(): AppContainer =
    (LocalContext.current.applicationContext as AppContainerOwner).container
