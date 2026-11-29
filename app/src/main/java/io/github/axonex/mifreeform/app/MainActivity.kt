package io.github.axonex.mifreeform.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.axonex.mifreeform.R
import io.github.axonex.mifreeform.util.Const

class MainActivity : Activity() {

    private lateinit var statusView: TextView
    private val mainHandler = Handler(Looper.getMainLooper())
    private var stateReceived = false

    private val timeout = Runnable {
        if (!stateReceived) statusView.text = getString(R.string.status_inactive)
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val i = intent ?: return
            stateReceived = true
            mainHandler.removeCallbacks(timeout)
            val version = i.getStringExtra(Const.EXTRA_VERSION) ?: "?"
            val openCount = i.getIntExtra(Const.EXTRA_OPEN_COUNT, 0)
            statusView.text = getString(R.string.status_active, 102, version) + "\n" +
                getString(R.string.status_windows, openCount)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
    }

    override fun onResume() {
        super.onResume()
        registerStateReceiver()
        requestState()
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(stateReceiver)
        } catch (t: Throwable) {
        }
        mainHandler.removeCallbacks(timeout)
    }

    private fun buildLayout(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(28))
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "libxposed 102 · LineageOS 24 (Android 17)"
            textSize = 13f
            alpha = 0.7f
            setPadding(0, dp(2), 0, dp(18))
        })
        statusView = TextView(this).apply {
            text = getString(R.string.status_checking)
            textSize = 15f
            setPadding(0, 0, 0, dp(18))
        }
        root.addView(statusView)

        root.addView(button(R.string.open_picker) {
            startActivity(Intent(this, AppPickerActivity::class.java))
        })
        root.addView(button(R.string.open_current) {
            StatusClient.send(this, Const.ACTION_CURRENT_TO_WINDOW)
        })
        root.addView(button(R.string.reset_all) {
            StatusClient.send(this, Const.ACTION_RESET_ALL)
        })
        root.addView(button(R.string.settings) {
            startActivity(Intent(this, SettingsActivity::class.java))
        })

        root.addView(TextView(this).apply {
            text = getString(R.string.recents_hint)
            textSize = 13f
            alpha = 0.7f
            setPadding(0, dp(20), 0, 0)
        })
        return ScrollView(this).apply { addView(root) }
    }

    private fun button(textRes: Int, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = getString(textRes)
            isAllCaps = false
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
    }

    private fun requestState() {
        stateReceived = false
        statusView.text = getString(R.string.status_checking)
        StatusClient.send(this, Const.ACTION_GET_STATE)
        mainHandler.removeCallbacks(timeout)
        mainHandler.postDelayed(timeout, 2500)
    }

    private fun registerStateReceiver() {
        val filter = IntentFilter(Const.ACTION_STATE)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(stateReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(stateReceiver, filter)
            }
        } catch (t: Throwable) {
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
