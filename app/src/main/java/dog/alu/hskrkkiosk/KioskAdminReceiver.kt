package dog.alu.hskrkkiosk

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context

/**
 * Device admin receiver. Required so the app can be provisioned as Device Owner via
 * `adb shell dpm set-device-owner dog.alu.hskrkkiosk/.KioskAdminReceiver`.
 *
 * Being device owner unlocks reading the real WiFi MAC and silent screen pinning. The app
 * still works as a regular app without it (with graceful fallbacks).
 */
class KioskAdminReceiver : DeviceAdminReceiver() {
    companion object {
        fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, KioskAdminReceiver::class.java)
    }
}
