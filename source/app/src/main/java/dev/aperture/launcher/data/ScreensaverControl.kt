package dev.aperture.launcher.data

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Makes Aperture Ambient the TV's own screensaver, and sets how long the TV waits before starting it.
 * Choosing the screensaver needs WRITE_SECURE_SETTINGS (Aperture already has it); the wait time is a plain system
 * setting that also needs "Modify system settings", allowed once over adb.
 */
class ScreensaverControl(private val context: Context) {
    private val resolver get() = context.contentResolver
    private val apertureDream = ComponentName(context, "dev.aperture.launcher.ApertureDream").flattenToString()

    val canChooseScreensaver: Boolean
        get() = context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    val canSetTimeout: Boolean get() = Settings.System.canWrite(context)

    /** The screensaver the TV is set to, as "package/class", or null for the TV's own default. */
    val current: String? get() = runCatching { Settings.Secure.getString(resolver, COMPONENTS) }.getOrNull()

    val isAperture: Boolean get() = current?.split(',')?.any { it.trim() == apertureDream } == true

    /** Other installed screensaver apps (not Aperture): component "package/class" to its display name. */
    fun thirdParty(): List<Pair<String, String>> = runCatching {
        val pm = context.packageManager
        // Other launchers (they only carry a screensaver as a side feature) are left out of the list.
        val launchers = pm.queryIntentActivities(
            android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0,
        ).map { it.activityInfo.packageName }.toSet()
        pm.queryIntentServices(android.content.Intent("android.service.dreams.DreamService"), 0)
            .filter { it.serviceInfo.packageName != context.packageName && it.serviceInfo.packageName !in launchers }
            .map {
                ComponentName(it.serviceInfo.packageName, it.serviceInfo.name).flattenToString() to
                    it.loadLabel(pm).toString()
            }
            .sortedBy { it.second.lowercase() }
    }.getOrDefault(emptyList())

    /**
     * Starts whichever screensaver is selected right now, like the TV does when it goes idle.
     * Uses SystemUI's own "start screensaver" activity; not every TV ships it, so this can fail.
     */
    fun startNow(): Boolean = runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_MAIN)
                .setClassName("com.android.systemui", "com.android.systemui.Somnambulator")
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    }.getOrDefault(false)

    /** Selects any screensaver by component, or null for the TV's default. */
    fun select(component: String?): Boolean = runCatching {
        Settings.Secure.putString(resolver, COMPONENTS, component)
    }.getOrDefault(false)

    /** Makes Aperture Ambient the screensaver, or puts [previous] (null = the TV's default) back. */
    fun setAperture(on: Boolean, previous: String?): Boolean = runCatching {
        Settings.Secure.putString(resolver, COMPONENTS, if (on) apertureDream else previous)
    }.getOrDefault(false)

    /** Minutes of inactivity before the screensaver starts, or null if unknown. */
    val timeoutMinutes: Int?
        get() = runCatching { Settings.System.getInt(resolver, Settings.System.SCREEN_OFF_TIMEOUT) }
            .getOrNull()?.takeIf { it > 0 }?.let { (it / 60_000) }

    fun setTimeoutMinutes(minutes: Int): Boolean = runCatching {
        Settings.System.putInt(resolver, Settings.System.SCREEN_OFF_TIMEOUT, minutes * 60_000)
    }.getOrDefault(false)

    private companion object {
        // Not in the public SDK, but the same setting the TV's own screensaver picker writes.
        const val COMPONENTS = "screensaver_components"
    }
}
