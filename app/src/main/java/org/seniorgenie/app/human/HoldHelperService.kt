package org.seniorgenie.app.human

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * An accessibility service that does nothing on its own.
 *
 * Android silences the microphone for normal apps during a phone call. It
 * makes an exception for apps that run an accessibility service and record
 * with the VOICE_RECOGNITION source. Turning this service on lets
 * SeniorGenie keep hearing the speaker while it waits on hold.
 *
 * It asks for no events and cannot read the screen (see
 * res/xml/hold_helper_service.xml). Not allowed on Google Play; this is a
 * sideloaded test build.
 */
class HoldHelperService : AccessibilityService() {

    override fun onServiceConnected() {
        running = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        /** True while the system has the service bound. */
        @Volatile
        var running = false
            private set

        /** True if the user turned the service on in Accessibility settings. */
        fun isEnabled(context: Context): Boolean {
            val list = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val me = ComponentName(context, HoldHelperService::class.java)
            return list.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
