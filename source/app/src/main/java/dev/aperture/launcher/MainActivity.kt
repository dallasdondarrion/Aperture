package dev.aperture.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.aperture.launcher.ui.ThemeState
import dev.aperture.launcher.ui.ApertureApp
import dev.aperture.launcher.ui.ApertureTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var state: LauncherState

    companion object {
        const val EXTRA_SHOW_APP_SWITCHER = "dev.aperture.launcher.SHOW_APP_SWITCHER"
        const val EXTRA_CAPTURED_BUTTON = "dev.aperture.launcher.CAPTURED_BUTTON"
        /** Opens one of Aperture's own pages ("aperture" menu or "screensaver" settings), from the settings flyout. */
        const val EXTRA_OPEN_PAGE = "dev.aperture.launcher.OPEN_PAGE"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeState.load(applicationContext)
        dev.aperture.launcher.ui.ArtTint.load(applicationContext)
        dev.aperture.launcher.ui.Sfx.init(applicationContext)
        dev.aperture.launcher.viz.VizSettings.load(applicationContext)
        state = LauncherState(applicationContext, lifecycleScope)
        // No accessibility tree: Aperture's own Home-button helper is an accessibility service, and while any
        // service is on, Compose rebuilds and re-sorts a screen-reader description of every element on
        // every animated frame (measured: ~70% of the main thread in music mode). Focus, navigation and
        // clicks don't use it.
        setContent {
            ApertureTheme {
                androidx.compose.foundation.layout.Box(
                    androidx.compose.ui.Modifier.clearAndSetSemantics { }.onFocusChanged { state.anyFocused = it.hasFocus },
                ) { ApertureApp(state) }
            }
        }
        if (intent.hasExtra(EXTRA_CAPTURED_BUTTON)) state.receiveCapturedButton(intent.getIntExtra(EXTRA_CAPTURED_BUTTON, KeyEvent.KEYCODE_UNKNOWN))
        else if (intent.getBooleanExtra(EXTRA_SHOW_APP_SWITCHER, false)) state.openAppSwitcher()
        else if (intent.hasExtra(EXTRA_OPEN_PAGE)) state.openPage(intent.getStringExtra(EXTRA_OPEN_PAGE))
        // Fresh start right after the TV boots: play the intro.
        if (!intent.hasExtra(EXTRA_CAPTURED_BUTTON) && !intent.hasExtra(EXTRA_OPEN_PAGE) && !intent.getBooleanExtra(EXTRA_SHOW_APP_SWITCHER, false) && android.os.SystemClock.elapsedRealtime() < 10 * 60_000L) state.playIntro()
        registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
        })
        // While Aperture is on screen, keep the weather and blocked counter fresh.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    state.refreshExtras()
                    delay(60_000)
                }
            }
        }
        // Idle check for Aperture Ambient.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(5_000)
                    state.checkIdle()
                }
            }
        }
    }

    /** Screen off arms the wake-up intro; screen on plays it if Aperture is what's showing. */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> state.onScreenOff()
                Intent.ACTION_SCREEN_ON -> {
                    state.onScreenOn(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    lifecycleScope.launch { delay(1_500); state.refocusIfLost() }
                }
            }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenReceiver) }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        // First button press after waking with nothing focused: put focus back, so the next press works.
        if (down && !state.anyFocused) state.refocusIfLost()
        if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
            if (state.onKey(event.keyCode, down)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStart() {
        super.onStart()
        state.setLauncherVisibility(true)
        state.nowPlaying.start()
        state.startWatchNextUpdates()
    }

    override fun onStop() {
        state.setLauncherVisibility(false)
        state.nowPlaying.stop()
        state.stopWatchNextUpdates()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        state.monitorDeviceProgress(true)
        state.refreshDnsPermission()
        HomeServiceGuard.ensureEnabled(this)
        state.resetIdle()
        state.onResumedForIntro()
        state.refreshExtras()
        state.refreshApps()
        state.refreshWatching()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when {
            intent.hasExtra(EXTRA_CAPTURED_BUTTON) -> state.receiveCapturedButton(intent.getIntExtra(EXTRA_CAPTURED_BUTTON, KeyEvent.KEYCODE_UNKNOWN))
            intent.getBooleanExtra(EXTRA_SHOW_APP_SWITCHER, false) -> state.openAppSwitcher()
            intent.hasExtra(EXTRA_OPEN_PAGE) -> state.openPage(intent.getStringExtra(EXTRA_OPEN_PAGE))
            else -> state.onHomePressed()
        }
        checkFocusOnWindowFocus = true
    }

    /**
     * When Aperture comes back to the front, Android gives focus to the first focusable item (the wordmark,
     * top-left) once the window is focused — after our own focus request has already run. So check again
     * at that moment and move focus to Continue Watching if it landed on the wordmark by default.
     */
    private var checkFocusOnWindowFocus = true

    override fun onPause() {
        super.onPause()
        state.monitorDeviceProgress(false)
        state.cancelMove()
        checkFocusOnWindowFocus = true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) lifecycleScope.launch { delay(700); state.refocusIfLost() }
        if (!hasFocus || !checkFocusOnWindowFocus) return
        checkFocusOnWindowFocus = false
        lifecycleScope.launch {
            delay(80)
            if (state.wordmarkFocused && !state.apertureMenuOpen) state.focusHome()
        }
    }
}
