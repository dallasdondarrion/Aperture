package dev.aperture.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.compose.ui.graphics.toArgb
import java.util.Date

/**
 * The settings flyout: a compact panel in the top-right corner (about the size of Google TV's quick settings) with
 * the date and time, an "All settings" button and shortcuts to the TV's own settings screens. It is drawn as an
 * accessibility overlay by the Home helper, so it appears over whatever app is on screen. Navigation uses the
 * remote's arrow keys, which the helper forwards to [handleKey].
 */
class SettingsFlyout(
    private val context: Context,
    /** Called after the panel closes because Home was pressed. */
    private val onHome: () -> Unit,
) {
    private class Item(val id: String, val label: String, val icon: Int)

    // Rows of items; row 0 is the "All settings" button on its own.
    private val rows: List<List<Item>> = listOf(
        listOf(Item("all", "System", R.drawable.ic_flyout_gear)),
        listOf(Item("aperture", "Aperture", R.drawable.ic_flyout_home), Item("screensaver", "Screensaver", R.drawable.ic_flyout_photo)),
        listOf(Item("inputs", "Inputs", R.drawable.ic_flyout_input), Item("display", "Display", R.drawable.ic_flyout_tv)),
        listOf(Item("sound", "Sound", R.drawable.ic_flyout_volume), Item("wifi", "Wi-Fi", R.drawable.ic_flyout_wifi)),
        listOf(Item("bluetooth", "Bluetooth", R.drawable.ic_flyout_bluetooth), Item("accessibility", "Accessibility", R.drawable.ic_flyout_accessibility)),
    )

    private var root: LinearLayout? = null
    private var views: List<List<View>> = emptyList()
    private var row = 1
    private var col = 0

    val isShowing: Boolean get() = root != null

    fun show() {
        dismiss()
        dev.aperture.launcher.ui.ThemeState.load(context.applicationContext)
        val sheet = dev.aperture.launcher.ui.Aperture.Sheet.toArgb()
        val manrope = runCatching { context.resources.getFont(R.font.manrope) }.getOrNull()
        fun face(weight: Int): Typeface =
            manrope?.let { runCatching { Typeface.create(it, weight, false) }.getOrNull() } ?: Typeface.DEFAULT_BOLD

        row = 1; col = 0
        val now = Date()
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            background = rounded(sheet, dp(22))
        }

        // Header: date and time on the left, "All settings" on the right.
        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val clock = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        clock.addView(TextView(context).apply {
            text = android.text.format.DateFormat.format("EEE, MMM d", now)
            setTextColor(DIM); textSize = 11f; typeface = face(500)
        })
        clock.addView(TextView(context).apply {
            text = DateFormat.getTimeFormat(context).format(now)
            setTextColor(TEXT); textSize = 24f; typeface = face(700)
        })
        header.addView(clock, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val allSettings = rows[0][0]
        val allView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            addView(circleIcon(allSettings.icon), LinearLayout.LayoutParams(dp(34), dp(34)))
            addView(TextView(context).apply {
                text = allSettings.label; setTextColor(TEXT); textSize = 9f; typeface = face(600)
                gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0)
            })
        }
        header.addView(allView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        panel.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        val built = mutableListOf<List<View>>(listOf(allView))
        for (r in 1 until rows.size) {
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val tiles = rows[r].map { item ->
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(11), 0, dp(8), 0)
                    addView(ImageView(context).apply {
                        setImageResource(item.icon)
                        setColorFilter(TEXT)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }, LinearLayout.LayoutParams(dp(18), dp(18)))
                    addView(TextView(context).apply {
                        text = item.label; setTextColor(TEXT); textSize = 11f; typeface = face(600)
                        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(dp(8), 0, 0, 0)
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                }.also { tile ->
                    line.addView(tile, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                        marginStart = dp(3); marginEnd = dp(3)
                    })
                }
            }
            built += tiles
            panel.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5)
            })
        }
        views = built
        root = panel
        refreshHighlight()
        try {
            val params = WindowManager.LayoutParams(
                dp(PANEL_WIDTH_DP),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_DIM_BEHIND,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = dp(16); y = dp(16)
                dimAmount = 0.45f
                title = "Aperture Settings"
            }
            (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(panel, params)
        } catch (e: Exception) {
            Log.w("ApertureHome", "Could not show settings flyout", e)
            root = null
            views = emptyList()
        }
    }

    fun dismiss() {
        val view = root ?: return
        runCatching { (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view) }
        root = null
        views = emptyList()
    }

    /** Handles a key press (down) while the panel is open. Returns true if the key was used. */
    fun handleKey(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> dismiss()
            KeyEvent.KEYCODE_HOME -> { dismiss(); onHome() }
            KeyEvent.KEYCODE_DPAD_LEFT -> { col = (col - 1).coerceAtLeast(0); refreshHighlight() }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { col = (col + 1).coerceAtMost(rows[row].size - 1); refreshHighlight() }
            KeyEvent.KEYCODE_DPAD_UP -> { row = (row - 1).coerceAtLeast(0); col = col.coerceAtMost(rows[row].size - 1); refreshHighlight() }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                row = (row + 1).coerceAtMost(rows.size - 1); col = col.coerceAtMost(rows[row].size - 1); refreshHighlight()
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> activate(rows[row][col].id)
            else -> return false
        }
        return true
    }

    private fun refreshHighlight() {
        views.forEachIndexed { r, list ->
            list.forEachIndexed { c, v ->
                val selected = r == row && c == col
                v.background = if (r == 0) {
                    rounded(if (selected) SELECTED_FILL else Color.TRANSPARENT, dp(16))
                } else {
                    rounded(if (selected) SELECTED_FILL else TILE_FILL, dp(14), if (selected) Color.argb(220, 255, 255, 255) else 0)
                }
            }
        }
    }

    private fun activate(id: String) {
        dismiss()
        when (id) {
            "all" -> open(Intent(Settings.ACTION_SETTINGS))
            "aperture" -> openAperture("aperture")
            "screensaver" -> openAperture("screensaver")
            "display" -> open(Intent(Settings.ACTION_DISPLAY_SETTINGS))
            "sound" -> open(
                Intent("com.android.tv.action.VIEW_SOUND_SETTINGS"),
                Intent(Settings.ACTION_SOUND_SETTINGS),
            )
            "wifi" -> open(Intent(Settings.ACTION_WIFI_SETTINGS))
            "bluetooth" -> open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            "accessibility" -> open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            "inputs" -> open(
                Intent("com.android.tv.action.VIEW_INPUTS"),
                Intent("com.google.android.tv.action.DISPLAY_INPUTS"),
                Intent("com.android.tv.intent.action.OPEN_INPUTS"),
            )
        }
    }

    private fun openAperture(page: String) {
        open(
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_PAGE, page)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }

    /** Starts the first of [candidates] this TV can open; says so if none can. */
    private fun open(vararg candidates: Intent) {
        for (intent in candidates) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        Toast.makeText(context, "This TV can't open that screen from here", Toast.LENGTH_SHORT).show()
    }

    private fun circleIcon(icon: Int) = ImageView(context).apply {
        setImageResource(icon)
        setColorFilter(DARK_ICON)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(TEXT) }
    }

    private fun rounded(color: Int, radius: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        if (stroke != 0) setStroke(dp(2), stroke)
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        /** About the width of Google TV's quick settings panel (Nuvio's is wider). */
        const val PANEL_WIDTH_DP = 300
        val TEXT: Int = Color.argb(255, 244, 245, 247)
        val DIM: Int = Color.argb(179, 244, 245, 247)
        val DARK_ICON: Int = Color.argb(255, 20, 22, 28)
        val TILE_FILL: Int = Color.argb(20, 255, 255, 255)
        val SELECTED_FILL: Int = Color.argb(46, 255, 255, 255)
    }
}
