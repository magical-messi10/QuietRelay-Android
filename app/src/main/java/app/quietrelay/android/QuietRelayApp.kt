package app.quietrelay.android

import android.app.Application

class QuietRelayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppVisualCache.ensureRegistered(this)
    }

    val relay by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { RelayManager(this) }
}
