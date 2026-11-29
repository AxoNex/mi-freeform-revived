package io.github.axonex.mifreeform.app

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import io.github.axonex.mifreeform.R
import io.github.axonex.mifreeform.util.Const

/**
 * Lists launchable apps; tapping one asks system_server to open it in a floating window.
 */
class AppPickerActivity : Activity() {

    private data class Entry(
        val label: String,
        val packageName: String,
        val component: ComponentName,
        val icon: Drawable?
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val entries = loadApps()
        val list = ListView(this)
        if (entries.isEmpty()) {
            list.emptyView = TextView(this).apply { text = getString(R.string.no_apps) }
        }
        list.adapter = EntryAdapter(entries)
        list.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
            val entry = entries[position]
            StatusClient.send(this, Const.ACTION_CREATE_WINDOW) {
                it.putExtra(Const.EXTRA_COMPONENT, entry.component)
            }
            finish()
        }
        setContentView(list)
    }

    private fun loadApps(): List<Entry> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val seen = HashSet<String>()
        return pm.queryIntentActivities(intent, 0).mapNotNull { info ->
            val activityInfo = info.activityInfo ?: return@mapNotNull null
            val pkg = activityInfo.packageName
            if (pkg == packageName || !seen.add(pkg)) return@mapNotNull null
            Entry(
                label = info.loadLabel(pm).toString(),
                packageName = pkg,
                component = ComponentName(pkg, activityInfo.name),
                icon = try {
                    info.loadIcon(pm)
                } catch (t: Throwable) {
                    null
                }
            )
        }.sortedBy { it.label.lowercase() }
    }

    private inner class EntryAdapter(private val items: List<Entry>) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row: LinearLayout = (convertView as? LinearLayout) ?: LinearLayout(this@AppPickerActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                addView(ImageView(this@AppPickerActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                })
                addView(LinearLayout(this@AppPickerActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), 0, 0, 0)
                    addView(TextView(this@AppPickerActivity).apply { textSize = 16f })
                    addView(TextView(this@AppPickerActivity).apply { textSize = 12f; alpha = 0.6f })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            val entry = items[position]
            val iconView = row.getChildAt(0) as ImageView
            iconView.setImageDrawable(entry.icon)
            val texts = row.getChildAt(1) as LinearLayout
            (texts.getChildAt(0) as TextView).text = entry.label
            (texts.getChildAt(1) as TextView).text = entry.packageName
            return row
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
