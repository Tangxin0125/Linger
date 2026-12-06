package com.linger.wear

import android.app.Application
import androidx.work.Configuration
import com.linger.wear.data.AppContainer

class LingerApp : Application(), Configuration.Provider {

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    lateinit var container: AppContainer
        private set

    internal val interfaceLanguage
        get() = container.settingsRepository.settings.value.interfaceLanguage

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.start()
    }
}
