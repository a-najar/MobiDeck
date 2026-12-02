package dev.youdroid.mobideck

import android.app.Application
import dev.youdroid.mobideck.di.AppContainer
import dev.youdroid.mobideck.di.AppContainerOwner
import dev.youdroid.mobideck.platform.relay.startRelayServiceOnTransfers

class MobiDeckApplication : Application(), AppContainerOwner {
    override val container: AppContainer by lazy { AppContainer(this, ::startRelayServiceOnTransfers) }
}
