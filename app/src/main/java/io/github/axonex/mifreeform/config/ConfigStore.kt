package io.github.axonex.mifreeform.config

import io.github.axonex.mifreeform.util.MLog
import java.io.File

object ConfigStore {
    private val file = File("/data/system/mifreeform.json")

    @Volatile
    var current: Config = Config()
        private set

    fun load(): Config {
        current = try {
            if (file.exists()) Config.fromJson(file.readText()) else Config()
        } catch (t: Throwable) {
            MLog.w("failed to read config: $t")
            Config()
        }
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
