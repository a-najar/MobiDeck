package dev.youdroid.mobideck

import android.app.Application
import dev.youdroid.mobideck.di.AppContainer

class MobiDeckApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}
