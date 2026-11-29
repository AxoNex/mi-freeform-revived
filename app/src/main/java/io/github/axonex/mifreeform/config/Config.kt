package io.github.axonex.mifreeform.config

import org.json.JSONObject

/**
 * Module configuration.
 *
 * In the freeform design there is no virtual display any more, so the old density / flags
 * settings are gone. The window is a normal freeform task, and the settings describe how it
 * should be created:
 *
 *  - [windowScalePercent] is the initial window width, as a percentage of the screen width;
 *  - [aspectPercent] is the long edge of the task, as a percentage of the screen long edge.
 *    The short edge always follows the screen, so a value of 80 makes the task shape
 *    (0.8 * long) x (short), exactly like the old virtual display resolution;
 *  - [hideSystemCaption] hides the window decoration drawn by the system shell so the module
 *    can draw its own bars instead.
 */
data class Config(
    var windowScalePercent: Int = DEFAULT_SCALE_PERCENT,
    var aspectPercent: Int = DEFAULT_ASPECT_PERCENT,
    var hideSystemCaption: Boolean = true,
) {
    fun copyFrom(other: Config) {
        windowScalePercent = other.windowScalePercent
        aspectPercent = other.aspectPercent
        hideSystemCaption = other.hideSystemCaption
    }

    fun toJson(): String = JSONObject().apply {
        put("configVersion", CONFIG_VERSION)
        put("windowScalePercent", windowScalePercent)
        put("aspectPercent", aspectPercent)
        put("hideSystemCaption", hideSystemCaption)
    }.toString()

    companion object {
        const val CONFIG_VERSION = 4
        const val MIN_SCALE_PERCENT = 20
        const val MAX_SCALE_PERCENT = 100
        const val MIN_ASPECT_PERCENT = 50
        const val MAX_ASPECT_PERCENT = 100
        const val DEFAULT_SCALE_PERCENT = 55
        const val DEFAULT_ASPECT_PERCENT = 80

        fun fromJson(json: String?): Config {
            val config = Config()
            if (json.isNullOrBlank()) return config
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return config
            config.windowScalePercent = obj.optInt("windowScalePercent", DEFAULT_SCALE_PERCENT)
                .coerceIn(MIN_SCALE_PERCENT, MAX_SCALE_PERCENT)
            config.aspectPercent = obj.optInt("aspectPercent", DEFAULT_ASPECT_PERCENT)
                .coerceIn(MIN_ASPECT_PERCENT, MAX_ASPECT_PERCENT)
            config.hideSystemCaption = obj.optBoolean("hideSystemCaption", true)
            return config
        }
    }
}
