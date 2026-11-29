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
    /**
     * Initial window size as a percentage of the real screen width. The window keeps the
     * screen aspect ratio, so this single value also determines its height.
     */
    var windowScalePercent: Int = 55,

    /**
     * Longer edge of the virtual display as a percentage of the real screen's longer edge. The
     * shorter edge keeps its real value, so this also changes the aspect ratio and how large the
     * app looks inside the window.
     */
    var longEdgePercent: Int = DEFAULT_LONG_EDGE_PERCENT
) {
    fun toJson(): String = JSONObject().apply {
        put("configVersion", CONFIG_VERSION)
        put("densityDpi", densityDpi)
        put("flags", flags)
        put("coloredController", coloredController)
        put("windowfy", windowfy)
        put("surfaceView", surfaceView)
        put("recentsBackHome", recentsBackHome)
        put("windowScalePercent", windowScalePercent)
        put("longEdgePercent", longEdgePercent)
    }.toString()

    fun copyFrom(other: Config) {
        densityDpi = other.densityDpi
        flags = other.flags
        coloredController = other.coloredController
        windowfy = other.windowfy
        surfaceView = other.surfaceView
        recentsBackHome = other.recentsBackHome
        windowScalePercent = other.windowScalePercent
        longEdgePercent = other.longEdgePercent
    }

    companion object {
        const val CONFIG_VERSION = 4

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

        const val MIN_SCALE_PERCENT = 15
        const val MAX_SCALE_PERCENT = 100
        const val DEFAULT_LONG_EDGE_PERCENT = 75
        const val MIN_LONG_EDGE_PERCENT = 40
        const val MAX_LONG_EDGE_PERCENT = 100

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
                c.windowScalePercent = o.optInt("windowScalePercent", c.windowScalePercent)
                    .coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT)
                c.longEdgePercent = o.optInt("longEdgePercent", c.longEdgePercent)
                    .coerceIn(MIN_LONG_EDGE_PERCENT, MAX_LONG_EDGE_PERCENT)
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
         *
         * Version 2 had a freely resized window; the screen-aspect scaling model replaced it.
         */
        private fun migrateLegacy(c: Config, o: JSONObject) {
            val version = o.optInt("configVersion", 1)
            if (version < 2) {
                if (o.optInt("densityDpi", LEGACY_DENSITY_DPI) == LEGACY_DENSITY_DPI) c.densityDpi = 0
                if (o.optInt("flags", LEGACY_FLAGS) == LEGACY_FLAGS) c.flags = DEFAULT_FLAGS
            }
            if (version < 3) {
                c.windowScalePercent = 55
            }
            if (version < 4) {
                c.longEdgePercent = DEFAULT_LONG_EDGE_PERCENT
            }
        }
    }
}
