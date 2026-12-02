package dev.youdroid.mobideck.di

/**
 * Implemented by the Android `Application` (in :androidApp) so ViewModel factories in :shared:app
 * can reach the process-wide [AppContainer] without depending on the app module.
 */
interface AppContainerOwner {
    val container: AppContainer
}
