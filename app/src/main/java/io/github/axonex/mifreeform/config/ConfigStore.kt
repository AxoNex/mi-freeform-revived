package io.github.axonex.mifreeform.config

import io.github.axonex.mifreeform.util.MLog
import java.io.File

object ConfigStore {
    private val file = File("/data/system/mifreeform.json")

    @Volatile
    var current: Config = Config()
        private set

    fun load(): Config {
        var needsWrite = false
        current = try {
            if (file.exists()) {
                val raw = file.readText()
                val parsed = Config.fromJson(raw)
                // Persist migrations so an upgraded install does not re-run them forever.
                needsWrite = !raw.contains("\"configVersion\":${Config.CONFIG_VERSION}")
                parsed
            } else {
                Config()
            }
        } catch (t: Throwable) {
            MLog.w("failed to read config: $t")
            Config()
        }
        if (needsWrite) save(current)
        return current
    }

    fun save(config: Config): Boolean = try {
        file.writeText(config.toJson())
        current = config
        true
    } catch (t: Throwable) {
        MLog.w("failed to write config: $t")
        false
    }
}
