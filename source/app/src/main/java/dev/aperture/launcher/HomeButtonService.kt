package dev.aperture.launcher

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.graphics.toArgb
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Makes the remote's Home button open Aperture, and keeps Google's home screen from staying up after the TV
 * starts or wakes. It only looks at the Home key and at which app's window comes to the front (package and
 * screen name); it never reads screen content. All other keys pass through.
 */
class HomeButtonService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var captureKeyRelease: Int? = null
    private var activeMappedTarget: String? = null
    private var recentAppsOverlay: LinearLayout? = null
    private var recentOverlayPackages: List<String> = emptyList()
    private var recentOverlayTiles: List<View> = emptyList()
    private var recentOverlaySelected = 0
    private val flyout by lazy { SettingsFlyout(this) { goHome() } }

    /** True while the last real screen to come to the front was the TV's own home screen (or another launcher). */
    private var stockHomeInFront = false

    /** Whether any real screen has come to the front since this service started. */
    private var sawWindow = false

    private var foregroundApp: String? = null
    private var sleeping = false
    private var appAtSleep: String? = null
    private var restoreUntil = 0L

    private fun clearWakeTarget() {
        appAtSleep = null
        restoreUntil = 0L
    }

    private val reclaimCheck = Runnable { reclaimIfStockHome() }

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    sleeping = true
                    appAtSleep = foregroundApp
                    restoreUntil = 0L
                    handler.removeCallbacks(reclaimCheck)
                    return
                }
                Intent.ACTION_SCREEN_ON -> {
                    sleeping = false
                    if (appAtSleep != null) restoreUntil = SystemClock.elapsedRealtime() + 5_000L
                }
            }
            if (!sleeping) scheduleReclaim()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_DREAMING_STOPPED)
            }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(wakeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(wakeReceiver, filter)
        }
        // The service starts a moment after the TV boots; Google's home screen may already be up with no window
        // event left to react to, so check once without waiting for one.
        val sinceBootMs = SystemClock.elapsedRealtime()
        Log.i("ApertureHome", "Home helper connected ${sinceBootMs / 1000}s after boot")
        if (RECLAIM_AT_BOOT && sinceBootMs < BOOT_WINDOW_MS) scheduleReclaim()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!sleeping && event.action == KeyEvent.ACTION_DOWN && event.keyCode in navigationKeys) clearWakeTarget()
        if (recentAppsOverlay != null) return handleRecentOverlayKey(event)
        if (flyout.isShowing) return handleFlyoutKey(event)
        val prefs = getSharedPreferences("veil", MODE_PRIVATE)
        // Consume the capture press so TV shortcuts (such as YouTube) cannot open their default app/store page.
        if (prefs.getBoolean("button_mapping_capture", false)) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) captureKeyRelease = event.keyCode
                    return true
                }
                KeyEvent.ACTION_UP -> {
                    if (captureKeyRelease == event.keyCode && !event.isCanceled) {
                        captureKeyRelease = null
                        prefs.edit().putBoolean("button_mapping_capture", false).apply()
                        try {
                            startActivity(
                                Intent(this, MainActivity::class.java)
                                    .putExtra(MainActivity.EXTRA_CAPTURED_BUTTON, event.keyCode)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                            )
                        } catch (_: Exception) { }
                    }
                    return true
                }
                else -> return true
            }
        }
        if (captureKeyRelease == event.keyCode && event.action == KeyEvent.ACTION_UP) {
            captureKeyRelease = null
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_HOME) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) goHome()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            activeMappedTarget = runCatching {
                val mappings = org.json.JSONArray(prefs.getString("button_mappings", "[]"))
                (0 until mappings.length()).firstNotNullOfOrNull { i ->
                    val item = mappings.optJSONObject(i) ?: return@firstNotNullOfOrNull null
                    item.optString("target").takeIf { item.optInt("key", KeyEvent.KEYCODE_UNKNOWN) == event.keyCode }
                }
            }.getOrNull()
        }
        val target = activeMappedTarget
        if (target == null) return false
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            try {
                if (target == "switcher") {
                    showRecentAppsOverlay()
                } else if (target == "settings") {
                    flyout.show()
                } else if (target.startsWith("app:")) {
                    val pkg = target.removePrefix("app:")
                    val launch = packageManager.getLeanbackLaunchIntentForPackage(pkg)
                        ?: packageManager.getLaunchIntentForPackage(pkg)
                    dev.aperture.launcher.data.RecentFilter.clearClosed(prefs, pkg)
                    launch?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let(::startActivity)
                }
            } catch (_: Exception) { }
            activeMappedTarget = null
        }
        return true
    }

    /** Recent apps opens as an accessibility overlay, so the current app stays on screen underneath it. */
    private fun showRecentAppsOverlay() {
        dismissRecentAppsOverlay()
        // Same colours as Aperture's own Recent Apps window: the active theme's frosted panel.
        dev.aperture.launcher.ui.ThemeState.load(applicationContext)
        val sheetColor = dev.aperture.launcher.ui.Aperture.Sheet.toArgb()
        val manrope = runCatching { resources.getFont(R.font.manrope) }.getOrNull()
        fun face(weight: Int) = manrope?.let { runCatching { android.graphics.Typeface.create(it, weight, false) }.getOrNull() }
        val prefs = getSharedPreferences("veil", MODE_PRIVATE)
        val packages = prefs.getString("recent_app_packages", "").orEmpty().split('|').filter { it.isNotBlank() && dev.aperture.launcher.data.RecentFilter.allowed(this, it) }.distinct()
        val entries = packages.mapNotNull { pkg ->
            val intent = packageManager.getLeanbackLaunchIntentForPackage(pkg)
                ?: packageManager.getLaunchIntentForPackage(pkg) ?: return@mapNotNull null
            val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }
                .getOrDefault(pkg)
            Triple(pkg, label, intent)
        }.take(6)
        if (entries.isEmpty()) return
        recentOverlayPackages = entries.map { it.first }
        recentOverlaySelected = 0
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            setPadding(dp(22), dp(18), dp(22), dp(18))
            background = rounded(sheetColor, dp(22))
            addView(TextView(this@HomeButtonService).apply {
                text = "Recent apps"
                setTextColor(TEXT_COLOR)
                textSize = 18f
                typeface = face(700) ?: android.graphics.Typeface.DEFAULT_BOLD
                gravity = Gravity.START
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(TextView(this@HomeButtonService).apply {
                text = "Choose an app to return to it"
                setTextColor(Color.argb(179, 244, 245, 247))
                textSize = 11f
                face(400)?.let { typeface = it }
                gravity = Gravity.START
                setPadding(0, dp(3), 0, dp(12))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val row = LinearLayout(this@HomeButtonService).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.START }
            val tiles = entries.mapIndexed { index, (pkg, label, intent) ->
                LinearLayout(this@HomeButtonService).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(7), dp(8), dp(7), dp(7))
                    background = tileBackground(index == recentOverlaySelected)
                    addView(ImageView(this@HomeButtonService).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setImageDrawable(runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull())
                    }, LinearLayout.LayoutParams(dp(48), dp(48)))
                    addView(TextView(this@HomeButtonService).apply {
                        text = label
                        setTextColor(TEXT_COLOR)
                        face(600)?.let { typeface = it }
                        textSize = 10.5f
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        gravity = Gravity.CENTER
                        setPadding(0, dp(5), 0, 0)
                    }, LinearLayout.LayoutParams(dp(90), LinearLayout.LayoutParams.WRAP_CONTENT))
                    setOnClickListener { launchRecentApp(intent) }
                }.also { tile ->
                    val lp = LinearLayout.LayoutParams(dp(106), dp(88))
                    lp.marginStart = dp(3); lp.marginEnd = dp(3)
                    row.addView(tile, lp)
                }
            }
            recentOverlayTiles = tiles
            addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        recentAppsOverlay = root
        try {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.CENTER
                title = "Aperture Recent Apps"
            }
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(root, params)
        } catch (e: Exception) {
            Log.w("ApertureHome", "Could not show recent-app overlay", e)
            recentAppsOverlay = null
            recentOverlayTiles = emptyList()
        }
    }

    /** The target ("switcher" or "app:<package>") mapped to this remote button, if any. */
    private fun mappedTargetFor(keyCode: Int): String? = runCatching {
        val mappings = org.json.JSONArray(getSharedPreferences("veil", MODE_PRIVATE).getString("button_mappings", "[]"))
        (0 until mappings.length()).firstNotNullOfOrNull { i ->
            val item = mappings.optJSONObject(i) ?: return@firstNotNullOfOrNull null
            item.optString("target").takeIf { item.optInt("key", KeyEvent.KEYCODE_UNKNOWN) == keyCode }
        }
    }.getOrNull()

    private fun handleRecentOverlayKey(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_UP) {
            if (captureKeyRelease == event.keyCode) captureKeyRelease = null
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return true
        // A mapped button pressed while the popup is open must not reach the TV's own action for that button.
        // Pressing the Recent Apps button again closes the popup.
        mappedTargetFor(event.keyCode)?.let { target ->
            if (event.repeatCount == 0) {
                captureKeyRelease = event.keyCode // swallow the key-up that follows once the popup is gone
                if (target == "switcher") dismissRecentAppsOverlay()
            }
            return true
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> dismissRecentAppsOverlay()
            KeyEvent.KEYCODE_HOME -> { dismissRecentAppsOverlay(); goHome() }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (event.repeatCount == 0) moveRecentSelection(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (event.repeatCount == 0) moveRecentSelection(1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (event.repeatCount == 0) {
                val pkg = recentOverlayPackages.getOrNull(recentOverlaySelected)
                val intent = pkg?.let { packageManager.getLeanbackLaunchIntentForPackage(it) ?: packageManager.getLaunchIntentForPackage(it) }
                if (pkg != null && intent != null) launchRecentApp(intent) else dismissRecentAppsOverlay()
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (event.repeatCount == 0) {
                val keep = recentOverlaySelected
                recentOverlayPackages.getOrNull(keep)?.let { closeApp(it); removeFromRecentList(it) }
                showRecentAppsOverlay()
                if (recentOverlayPackages.isNotEmpty()) {
                    recentOverlaySelected = keep.coerceAtMost(recentOverlayPackages.size - 1)
                    recentOverlayTiles.forEachIndexed { i, t -> t.background = tileBackground(i == recentOverlaySelected) }
                }
            }
            else -> return false
        }
        return true
    }

    private fun handleFlyoutKey(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_UP) {
            if (captureKeyRelease == event.keyCode) captureKeyRelease = null
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return true
        // The mapped settings button closes the panel again; any other mapped button must not reach the TV either.
        mappedTargetFor(event.keyCode)?.let { target ->
            if (event.repeatCount == 0) {
                captureKeyRelease = event.keyCode
                if (target == "settings") flyout.dismiss()
            }
            return true
        }
        if (event.repeatCount > 0 && event.keyCode in setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)) return true
        return flyout.handleKey(event.keyCode)
    }

    private fun moveRecentSelection(delta: Int) {
        if (recentOverlayPackages.isEmpty()) return
        recentOverlaySelected = (recentOverlaySelected + delta).mod(recentOverlayPackages.size)
        recentOverlayTiles.forEachIndexed { index, tile -> tile.background = tileBackground(index == recentOverlaySelected) }
    }

    /** Ends the app's background processes (same method Horizon Home Kit uses); never touches Aperture itself. */
    private fun closeApp(pkg: String) {
        if (pkg == packageName) return
        dev.aperture.launcher.data.RecentFilter.markClosed(getSharedPreferences("veil", MODE_PRIVATE), pkg)
        runCatching {
            (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).killBackgroundProcesses(pkg)
        }
    }

    private fun removeFromRecentList(pkg: String) {
        val prefs = getSharedPreferences("veil", MODE_PRIVATE)
        val recent = prefs.getString("recent_app_packages", "").orEmpty().split('|').filter { it.isNotBlank() && it != pkg }
        prefs.edit().putString("recent_app_packages", recent.joinToString("|")).apply()
    }

    private fun launchRecentApp(intent: Intent) {
        dismissRecentAppsOverlay()
        (intent.component?.packageName ?: intent.`package`)?.let {
            dev.aperture.launcher.data.RecentFilter.clearClosed(getSharedPreferences("veil", MODE_PRIVATE), it)
        }
        try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
    }

    private fun dismissRecentAppsOverlay() {
        val view = recentAppsOverlay ?: return
        runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(view) }
        recentAppsOverlay = null
        recentOverlayPackages = emptyList()
        recentOverlayTiles = emptyList()
        recentOverlaySelected = 0
    }


    private fun tileBackground(selected: Boolean) = rounded(
        if (selected) Color.argb(31, 255, 255, 255) else Color.TRANSPARENT,
        dp(16),
    )

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private var lastFireSettings = -10_000L

    private fun redirectFireSettings(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastFireSettings < 2000L) return true
        // Keep Amazon's working settings panel when its launcher is enabled or unknown.
        val stockDisabled = runCatching {
            !packageManager.getApplicationInfo("com.amazon.tv.launcher",
                android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).enabled
        }.getOrDefault(false)
        if (!stockDisabled) return false
        val intent = Intent(android.provider.Settings.ACTION_SETTINGS)
            .setPackage("com.wolf.tn").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            lastFireSettings = now
            true
        } catch (_: android.content.ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // If Google's home screen comes up (after boot, wake or any system event), replace it.
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        // Pop-ups (volume bar, dialogs, keyboards) say nothing about which screen the TV is on.
        val transient = pkg == "android" || pkg == "com.android.systemui" || cls.startsWith("android.")
        val stockHome = isStockHome(pkg, cls)
        if (sleeping) return
        // Fire OS opens this panel explicitly, bypassing normal button mapping.
        if (pkg == "com.amazon.tv.settings.v2" && cls == "com.amazon.tv.settings.v2.hud.HudActivity" &&
            redirectFireSettings()) return
        if (!transient) {
            val homeWindow = stockHome || (pkg == packageName && cls == MainActivity::class.java.name)
            if (homeWindow && restorePreviousApp()) return
            if (homeWindow) foregroundApp = null
            else if (pkg != GOOGLE_HOME && pkg != "com.google.android.tungsten.setupwraith") {
                if (pkg != appAtSleep) clearWakeTarget()
                foregroundApp = pkg
            }
            sawWindow = true
            stockHomeInFront = stockHome
            if (pkg != packageName && !stockHome && dev.aperture.launcher.data.RecentFilter.allowed(this, pkg) &&
                !dev.aperture.launcher.data.RecentFilter.isClosed(getSharedPreferences("veil", MODE_PRIVATE), pkg)) {
                val prefs = getSharedPreferences("veil", MODE_PRIVATE)
                val recent = prefs.getString("recent_app_packages", "").orEmpty().split('|').filter { it.isNotBlank() }
                prefs.edit().putString("recent_app_packages", (listOf(pkg) + recent.filterNot { it == pkg }).take(12).joinToString("|")).apply()
            }
            if (pkg == packageName) handler.removeCallbacks(reclaimCheck) // Aperture is up; nothing left to reclaim.
        }
        if (stockHome) goHome()
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        stopWatching()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        stopWatching()
        super.onDestroy()
    }

    private fun stopWatching() {
        dismissRecentAppsOverlay()
        flyout.dismiss()
        handler.removeCallbacks(reclaimCheck)
        runCatching { unregisterReceiver(wakeReceiver) }
    }

    /** Re-checks a few times as the TV settles after a wake or boot; each check does nothing if Aperture is up. */
    private fun scheduleReclaim() {
        handler.removeCallbacks(reclaimCheck)
        RECLAIM_DELAYS_MS.forEach { handler.postDelayed(reclaimCheck, it) }
    }

    private fun reclaimIfStockHome() {
        // Just booted and no screen has been seen yet: whatever is up is the TV's own start screen.
        val justBooted = RECLAIM_AT_BOOT && !sawWindow && SystemClock.elapsedRealtime() < BOOT_WINDOW_MS
        // Otherwise act only if the last screen seen was a stock home. If Aperture or an app you were watching is
        // in front, leave it alone.
        if (stockHomeInFront || justBooted) {
            Log.i("ApertureHome", "reclaiming Home (stockHomeInFront=$stockHomeInFront, justBooted=$justBooted)")
            if (!restorePreviousApp()) goHome()
        }
    }

    // A TV can show its Home activity over an app immediately after standby.
    // Bring the existing app task forward once, without clearing its detail screen.
    private fun restorePreviousApp(): Boolean {
        val pkg = appAtSleep ?: return false
        if (SystemClock.elapsedRealtime() >= restoreUntil) {
            clearWakeTarget()
            return false
        }
        clearWakeTarget()
        val launch = packageManager.getLeanbackLaunchIntentForPackage(pkg)
            ?: packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return runCatching {
            launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK
            startActivity(launch)
            handler.removeCallbacks(reclaimCheck)
            stockHomeInFront = false
            true
        }.getOrDefault(false)
    }

    /** Only the TV's own home *screen* (not its other screens, like an apps list or settings), or another launcher. */
    private fun isStockHome(pkg: String, cls: String): Boolean =
        (pkg == GOOGLE_HOME && cls.endsWith("HomeActivity")) || otherHomes.any { (p, c) -> p == pkg && c == cls }

    private fun goHome() {
        clearWakeTarget()
        try {
            startActivity(
                Intent(Intent.ACTION_MAIN, null, this, MainActivity::class.java)
                    .addCategory(Intent.CATEGORY_HOME).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                ),
            )
        } catch (_: Exception) {
            // Never crash the service; Google's home screen remains as a fallback.
        }
    }

    /**
     * The home screens other than Aperture installed on this TV (package, activity), e.g. Android TV's
     * com.google.android.tvlauncher or a TV maker's own launcher. Android's boot-time "FallbackHome"
     * in Settings is left out.
     */
    private val otherHomes: List<Pair<String, String>> by lazy {
        runCatching {
            packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
            ).map { it.activityInfo.packageName to it.activityInfo.name }
                .filter { (p, _) -> p != packageName && p != "com.android.settings" && p != "com.android.tv.settings" }
        }.getOrDefault(emptyList())
    }

    companion object {
        @Volatile private var instance: HomeButtonService? = null

        fun toggleFireRecents(): Boolean {
            val service = instance ?: return false
            service.handler.post {
                if (service.recentAppsOverlay != null) service.dismissRecentAppsOverlay()
                else {
                    service.flyout.dismiss()
                    service.showRecentAppsOverlay()
                }
            }
            return true
        }

        /** Opens the settings flyout over whatever is on screen. False if the Home helper isn't running. */
        fun showFlyoutFromApp(): Boolean {
            val service = instance ?: return false
            service.handler.post { service.flyout.show() }
            return true
        }

        private val navigationKeys = setOf(
            KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        )
        private const val GOOGLE_HOME = "com.google.android.apps.tv.launcherx"
        /** Aperture's text colour (#F4F5F7), used in the Recent Apps popup. */
        private val TEXT_COLOR: Int = Color.argb(255, 244, 245, 247)

        /**
         * Open Aperture on its own right after the TV boots, before any window event arrives. Set to false if a TV that
         * boots straight into an HDMI input or live TV gets interrupted by Aperture.
         */
        private const val RECLAIM_AT_BOOT = true

        /** "Just booted" means within this long of power-on (time since boot, not since the screen last woke). */
        private const val BOOT_WINDOW_MS = 3 * 60_000L

        /** Checks after a boot or wake, in ms. */
        private val RECLAIM_DELAYS_MS = longArrayOf(400L, 1_200L, 2_500L)
    }
}

// Fire OS dispatches a system action instead of a normal remote key event.
class FireRecentsActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == "com.amazon.tv.action.NAVIGATE_TO_RECENTS" &&
            !HomeButtonService.toggleFireRecents()) {
            startActivity(Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_SHOW_APP_SWITCHER, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
}
