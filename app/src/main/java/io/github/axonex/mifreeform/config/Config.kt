package io.github.axonex.mifreeform.config

import org.json.JSONObject

/**
 * Persisted module configuration. Stored by system_server in /data/system so that every
 * window (and the launcher hook) sees the same values.
 */
data class Config(
    var densityDpi: Int = 200,
    /** DisplayManager.VIRTUAL_DISPLAY_FLAG_* bit mask. */
    var flags: Int = DEFAULT_FLAGS,
    var coloredController: Boolean = false,
    /** 0 = move an existing task, 1 = start a new instance, 2 = automatic. */
    var windowfy: Int = 0,
    var surfaceView: Boolean = false,
    var recentsBackHome: Boolean = false,
    var showImeInWindow: Boolean = true,
    var defaultWindowWidth: Int = 260,
    var defaultWindowHeight: Int = 360
) {
    fun toJson(): String = JSONObject().apply {
        put("densityDpi", densityDpi)
        put("flags", flags)
        put("coloredController", coloredController)
        put("windowfy", windowfy)
        put("surfaceView", surfaceView)
        put("recentsBackHome", recentsBackHome)
        put("showImeInWindow", showImeInWindow)
        put("defaultWindowWidth", defaultWindowWidth)
        put("defaultWindowHeight", defaultWindowHeight)
    }.toString()

    fun copyFrom(other: Config) {
        densityDpi = other.densityDpi
        flags = other.flags
        coloredController = other.coloredController
        windowfy = other.windowfy
        surfaceView = other.surfaceView
        recentsBackHome = other.recentsBackHome
        showImeInWindow = other.showImeInWindow
        defaultWindowWidth = other.defaultWindowWidth
        defaultWindowHeight = other.defaultWindowHeight
    }

    companion object {
        /** SECURE | ROTATES_WITH_CONTENT | SHOULD_SHOW_SYSTEM_DECORATIONS | TRUSTED */
        const val DEFAULT_FLAGS = 1668

        fun fromJson(raw: String?): Config {
            val c = Config()
            if (raw.isNullOrEmpty()) return c
            try {
                val o = JSONObject(raw)
                c.densityDpi = o.optInt("densityDpi", c.densityDpi)
                c.flags = o.optInt("flags", c.flags)
                c.coloredController = o.optBoolean("coloredController", c.coloredController)
                c.windowfy = o.optInt("windowfy", c.windowfy)
                c.surfaceView = o.optBoolean("surfaceView", c.surfaceView)
                c.recentsBackHome = o.optBoolean("recentsBackHome", c.recentsBackHome)
                c.showImeInWindow = o.optBoolean("showImeInWindow", c.showImeInWindow)
                c.defaultWindowWidth = o.optInt("defaultWindowWidth", c.defaultWindowWidth)
                c.defaultWindowHeight = o.optInt("defaultWindowHeight", c.defaultWindowHeight)
            } catch (t: Throwable) {
            }
            return c
        }
    }
}
