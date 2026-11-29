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
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.axonex.mifreeform.R
import io.github.axonex.mifreeform.config.Config
import io.github.axonex.mifreeform.util.Const

class SettingsActivity : Activity() {

    private lateinit var density: EditText
    private lateinit var width: EditText
    private lateinit var height: EditText
    private lateinit var windowfy: RadioGroup
    private lateinit var surfaceView: CheckBox
    private lateinit var imeInWindow: CheckBox
    private lateinit var recentsBackHome: CheckBox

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

        density = numberField(root, R.string.density, 200)
        width = numberField(root, R.string.window_width, 260)
        height = numberField(root, R.string.window_height, 360)

        root.addView(label(R.string.windowfy))
        windowfy = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        for (textRes in intArrayOf(R.string.windowfy_move, R.string.windowfy_start, R.string.windowfy_auto)) {
            windowfy.addView(RadioButton(this).apply { text = getString(textRes) })
        }
        windowfy.check(windowfy.getChildAt(0).id)
        root.addView(windowfy)

        surfaceView = checkBox(root, R.string.use_surface_view)
        imeInWindow = checkBox(root, R.string.ime_in_window)
        recentsBackHome = checkBox(root, R.string.recents_back_home)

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
            densityDpi = density.text.toString().toIntOrNull()?.coerceIn(80, 640) ?: 200,
            flags = Config.DEFAULT_FLAGS,
            windowfy = windowfy.indexOfChild(findViewById(windowfy.checkedRadioButtonId)).coerceIn(0, 2),
            surfaceView = surfaceView.isChecked,
            showImeInWindow = imeInWindow.isChecked,
            recentsBackHome = recentsBackHome.isChecked,
            defaultWindowWidth = width.text.toString().toIntOrNull()?.coerceIn(120, 2000) ?: 260,
            defaultWindowHeight = height.text.toString().toIntOrNull()?.coerceIn(160, 2000) ?: 360
        )
        StatusClient.send(this, Const.ACTION_UPDATE_CONFIG) {
            it.putExtra(Const.EXTRA_CONFIG, config.toJson())
        }
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
    }

    private fun fill(config: Config) {
        density.setText(config.densityDpi.toString())
        width.setText(config.defaultWindowWidth.toString())
        height.setText(config.defaultWindowHeight.toString())
        val index = config.windowfy.coerceIn(0, 2)
        windowfy.check(windowfy.getChildAt(index).id)
        surfaceView.isChecked = config.surfaceView
        imeInWindow.isChecked = config.showImeInWindow
        recentsBackHome.isChecked = config.recentsBackHome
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

    private fun checkBox(parent: LinearLayout, textRes: Int): CheckBox {
        val box = CheckBox(this).apply {
            text = getString(textRes)
            setPadding(0, dp(8), 0, 0)
        }
        parent.addView(box)
        return box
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
