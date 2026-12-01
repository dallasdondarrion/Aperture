package dev.aperture.launcher

import android.service.dreams.DreamService
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.aperture.launcher.data.ContinueWatching
import dev.aperture.launcher.data.NextDnsStats
import dev.aperture.launcher.data.NowPlaying
import dev.aperture.launcher.data.PrivateDns
import dev.aperture.launcher.data.Tmdb
import dev.aperture.launcher.data.Trakt
import dev.aperture.launcher.data.ApertureCache
import dev.aperture.launcher.data.Weather
import dev.aperture.launcher.ui.AmbientScreen
import dev.aperture.launcher.ui.ThemeState
import dev.aperture.launcher.ui.ApertureTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Aperture Ambient as the system screensaver, replacing Google's ambient mode when the TV is idle in any app.
 * Shows the same screen as the in-launcher ambient. Any button press wakes the TV as usual.
 */
class ApertureDream : DreamService(), LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    private lateinit var nowPlaying: NowPlaying

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        ThemeState.load(applicationContext)
        dev.aperture.launcher.viz.VizSettings.load(applicationContext)
        nowPlaying = NowPlaying(applicationContext)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@ApertureDream)
            setViewTreeSavedStateRegistryOwner(this@ApertureDream)
            // No accessibility tree (see MainActivity): it was rebuilt on every animated frame.
            setContent {
                ApertureTheme {
                    androidx.compose.foundation.layout.Box(
                        androidx.compose.ui.Modifier.clearAndSetSemantics { },
                    ) { DreamContent() }
                }
            }
        }
        window?.decorView?.let {
            it.setViewTreeLifecycleOwner(this)
            it.setViewTreeSavedStateRegistryOwner(this)
        }
        setContentView(view)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        nowPlaying.start()
    }

    override fun onDreamingStopped() {
        nowPlaying.stop()
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        super.onDreamingStopped()
    }

    override fun onDestroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    @androidx.compose.runtime.Composable
    private fun DreamContent() {
        val ctx = applicationContext
        val dns = remember { PrivateDns(ctx) }
        var items by remember { mutableStateOf(ApertureCache.items) }
        var weather by remember { mutableStateOf(ApertureCache.weather) }
        var blocked by remember { mutableStateOf(ApertureCache.blocked) }
        // Fill anything the home screen hasn't loaded yet (e.g. after a reboot).
        LaunchedEffect(Unit) {
            withContext(Dispatchers.IO) {
                if (items.isEmpty()) {
                    val tracker = dev.aperture.launcher.data.currentTracker(ctx)
                    if (tracker.isConnected) runCatching { ContinueWatching.withArt(tracker.continueWatching(), Tmdb.forDevice(ctx)) }
                        .getOrNull()?.let { items = it; ApertureCache.items = it }
                }
                if (weather == null) Weather(ctx).current()?.let { weather = it; ApertureCache.weather = it }
                if (blocked == null && dns.isOn) NextDnsStats.blockedLast24h()?.let { blocked = it; ApertureCache.blocked = it }
            }
        }
        AmbientScreen(
            track = nowPlaying.track,
            items = items,
            weather = weather,
            blocked = blocked,
            dnsOn = dns.isOn,
            weeklyBlocked = ApertureCache.weeklyBlocked,
            seasonal = remember { ctx.getSharedPreferences("veil", MODE_PRIVATE).getBoolean("seasonal", true) },
            lyrics = remember { ctx.getSharedPreferences("veil", MODE_PRIVATE).getBoolean("lyrics_music", true) },
            trendingWindow = remember { ctx.getSharedPreferences("veil", MODE_PRIVATE).getString("ambient_trending_window", "day") ?: "day" },
            trendingMovieCount = remember { ctx.getSharedPreferences("veil", MODE_PRIVATE).getInt("ambient_movie_count", 5).coerceIn(0, 10) },
            trendingShowCount = remember { ctx.getSharedPreferences("veil", MODE_PRIVATE).getInt("ambient_show_count", 5).coerceIn(0, 10) },
            slideIntervalSeconds = remember { LauncherState.backgroundDuration(ctx.getSharedPreferences("veil", MODE_PRIVATE).getInt("ambient_switch_seconds", 30)) },
            visualizer = remember {
                ctx.getSharedPreferences("veil", MODE_PRIVATE).getString("music_style", "veil") == "viz" &&
                    dev.aperture.launcher.viz.VizSettings.supported(ctx) &&
                    ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            },
        )
    }
}
