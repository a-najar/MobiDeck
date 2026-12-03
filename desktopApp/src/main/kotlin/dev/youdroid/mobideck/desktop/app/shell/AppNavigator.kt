package dev.youdroid.mobideck.desktop.app.shell

import dev.youdroid.mobideck.desktop.server.api.CompanionApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch

/**
 * The selected section. Opens on [AppDestination.Status], moves once to the landing section when
 * the server first answers ([landingDestination]), unless the user picked a section before that.
 */
class AppNavigator(api: CompanionApi, scope: CoroutineScope) {
    private val current = MutableStateFlow(AppDestination.Status)
    val destination: StateFlow<AppDestination> = current.asStateFlow()

    @Volatile private var userChose = false

    init {
        scope.launch {
            val landing = combine(api.status, api.pairedDevices) { status, devices -> landingDestination(status, devices.size) }
                .mapNotNull { it }
                .first()
            if (!userChose) current.value = landing
        }
    }

    fun navigate(to: AppDestination) {
        userChose = true
        current.value = to
    }
}
