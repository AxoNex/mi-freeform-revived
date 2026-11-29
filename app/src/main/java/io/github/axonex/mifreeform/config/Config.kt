package io.github.axonex.mifreeform.config

import org.json.JSONObject

/**
 * Persisted module configuration. Stored by system_server in /data/system so that every
 * window (and the launcher hook) sees the same values.
 */
data class Config(
    /** Virtual display density in dpi; 0 follows the density of the real display. */
    var densityDpi: Int = 0,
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
        put("configVersion", CONFIG_VERSION)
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
        const val CONFIG_VERSION = 2

        /** VirtualDisplayConfig flags used by the first release. */
        private const val LEGACY_DENSITY_DPI = 200
        private const val LEGACY_FLAGS = 1668

        private const val FLAG_SECURE = 4
        private const val FLAG_TRUSTED = 1024

        /**
         * SECURE | TRUSTED only. Asking the system for status/navigation bar decorations
         * (VIRTUAL_DISPLAY_FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS, 512) makes Android 17 draw
         * a navigation bar – and run its desktop/taskbar shell – on top of the window content.
         */
        const val DEFAULT_FLAGS = FLAG_SECURE or FLAG_TRUSTED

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
                if (o.optInt("configVersion", 1) < CONFIG_VERSION) migrateLegacy(c, o)
            } catch (t: Throwable) {
            }
            return c
        }

        /**
         * Version 1 used a 200 dpi display with system decorations enabled. Because the
         * window itself is measured in real-device pixels, that made the virtual display
         * roughly twice as wide in dp as the window, so apps laid themselves out like on a
         * tablet and Android 17 started their desktop/taskbar shell.
         */
        private fun migrateLegacy(c: Config, o: JSONObject) {
            if (o.optInt("densityDpi", LEGACY_DENSITY_DPI) == LEGACY_DENSITY_DPI) c.densityDpi = 0
            if (o.optInt("flags", LEGACY_FLAGS) == LEGACY_FLAGS) c.flags = DEFAULT_FLAGS
        }
    }
}
