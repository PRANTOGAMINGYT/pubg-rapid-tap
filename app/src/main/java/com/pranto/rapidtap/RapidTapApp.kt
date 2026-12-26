package com.pranto.rapidtap

import android.app.Application
import com.pranto.rapidtap.data.SettingsStore
import com.pranto.rapidtap.engine.RootEngine

class RapidTapApp : Application() {
    val settings: SettingsStore by lazy { SettingsStore(this) }
    val rootEngine: RootEngine by lazy { RootEngine(this) }
}
