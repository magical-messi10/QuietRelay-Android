package app.quietrelay.android

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.telephony.TelephonyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal fun Context.hasPhoneStateAccess(): Boolean =
    checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

internal fun Context.allowed(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

class PhoneStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED || !context.hasPhoneStateAccess()) return
        val relay = (context.applicationContext as QuietRelayApp).relay
        when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                @Suppress("DEPRECATION")
                val number = if (context.allowed(Manifest.permission.READ_CALL_LOG))
                    intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)?.take(64).orEmpty() else ""
                val delivery = relay.phoneRinging(number) ?: return
                // On a cold start keep the process alive briefly, without holding up
                // subsequent state changes when the notification service is bound.
                if (!relay.view.value.connected) {
                    val result = goAsync()
                    CoroutineScope(Dispatchers.Default).launch {
                        try { withTimeoutOrNull(9_000L) { delivery.join() } }
                        finally { result.finish() }
                    }
                }
            }
            TelephonyManager.EXTRA_STATE_IDLE, TelephonyManager.EXTRA_STATE_OFFHOOK -> relay.phoneStoppedRinging()
        }
    }
}
