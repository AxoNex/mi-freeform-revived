package io.github.axonex.mifreeform.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.axonex.mifreeform.R
import io.github.axonex.mifreeform.config.Config
import io.github.axonex.mifreeform.util.Const

class SettingsActivity : Activity() {

    private lateinit var scale: EditText
    private lateinit var aspect: EditText
    private lateinit var hideCaption: CheckBox

    private val configReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val raw = intent?.getStringExtra(Const.EXTRA_CONFIG) ?: return
            fill(Config.fromJson(raw))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
    }

    override fun onResume() {
        super.onResume()
        registerConfigReceiver()
        StatusClient.send(this, Const.ACTION_GET_STATE)
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(configReceiver)
        } catch (t: Throwable) {
        }
    }

    private fun buildLayout(): ViewGroup {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(28))
        }

        root.addView(label(R.string.window_settings))
        scale = numberField(root, R.string.window_scale, Config.DEFAULT_SCALE_PERCENT)
        aspect = numberField(root, R.string.aspect_percent, Config.DEFAULT_ASPECT_PERCENT)

        hideCaption = CheckBox(this).apply {
            text = getString(R.string.hide_system_caption)
            isChecked = true
            setPadding(0, dp(12), 0, 0)
        }
        root.addView(hideCaption)

        root.addView(Button(this).apply {
            text = getString(R.string.save)
            isAllCaps = false
            setOnClickListener { save() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        })
        return ScrollView(this).apply { addView(root) }
    }

    private fun save() {
        val config = Config(
            windowScalePercent = scale.text.toString().toIntOrNull()
                ?.coerceIn(Config.MIN_SCALE_PERCENT, Config.MAX_SCALE_PERCENT)
                ?: Config.DEFAULT_SCALE_PERCENT,
            aspectPercent = aspect.text.toString().toIntOrNull()
                ?.coerceIn(Config.MIN_ASPECT_PERCENT, Config.MAX_ASPECT_PERCENT)
                ?: Config.DEFAULT_ASPECT_PERCENT,
            hideSystemCaption = hideCaption.isChecked,
        )
        StatusClient.send(this, Const.ACTION_UPDATE_CONFIG) {
            it.putExtra(Const.EXTRA_CONFIG, config.toJson())
        }
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
    }

    private fun fill(config: Config) {
        scale.setText(config.windowScalePercent.toString())
        aspect.setText(config.aspectPercent.toString())
        hideCaption.isChecked = config.hideSystemCaption
    }

    private fun numberField(parent: LinearLayout, labelRes: Int, value: Int): EditText {
        parent.addView(label(labelRes))
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(value.toString())
        }
        parent.addView(field)
        return field
    }

    private fun label(textRes: Int): TextView = TextView(this).apply {
        text = getString(textRes)
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun registerConfigReceiver() {
        val filter = IntentFilter(Const.ACTION_STATE)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(configReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(configReceiver, filter)
            }
        } catch (t: Throwable) {
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
