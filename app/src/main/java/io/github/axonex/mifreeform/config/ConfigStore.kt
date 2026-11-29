package io.github.axonex.mifreeform.config

import io.github.axonex.mifreeform.util.MLog
import java.io.File

object ConfigStore {
    private val file = File("/data/system/mifreeform.json")

    @Volatile
    private var loaded = false

    @Volatile
    private var value: Config = Config()

    val current: Config
        get() {
            if (!loaded) load()
            return value
        }

    fun load(): Config {
        var needsWrite = false
        val parsed = try {
            if (file.exists()) {
                val raw = file.readText()
                val result = Config.fromJson(raw)
                // Persist migrations so an upgraded install does not re-run them forever.
                needsWrite = !raw.contains("\"configVersion\":${Config.CONFIG_VERSION}")
                result
            } else {
                Config()
            }
        } catch (t: Throwable) {
            MLog.w("failed to read config: $t")
            Config()
        }
        value = parsed
        loaded = true
        if (needsWrite) save(parsed)
        return parsed
    }

    fun save(config: Config): Boolean = try {
        file.writeText(config.toJson())
        value = config
        loaded = true
        // SystemUI cannot read /data/system, so the caption switch travels through a property.
        publishCaptionFlag(config.hideSystemCaption)
        true
    } catch (t: Throwable) {
        MLog.w("failed to write config: $t")
        false
    }

    private fun publishCaptionFlag(hide: Boolean) {
        try {
            val cls = Class.forName("android.os.SystemProperties")
            cls.getMethod("set", String::class.java, String::class.java)
                .invoke(null, CAPTION_PROPERTY, if (hide) "1" else "0")
        } catch (t: Throwable) {
            // Only system_server may set this property; the module UI simply skips it.
        }
    }

    const val CAPTION_PROPERTY = "persist.mifreeform.hide_caption"
}
