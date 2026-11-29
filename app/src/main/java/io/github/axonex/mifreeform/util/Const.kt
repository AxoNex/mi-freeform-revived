package io.github.axonex.mifreeform.util

import io.github.axonex.mifreeform.BuildConfig

object Const {
    const val MODULE_PKG = "io.github.axonex.mifreeform"

    const val LAUNCHER_PKG = "com.android.launcher3"
    const val LAUNCHER_PKG_GOOGLE = "com.google.android.apps.nexuslauncher"
    const val SYSTEMUI_PKG = "com.android.systemui"

    private const val PREFIX = MODULE_PKG + ".action."

    /**
     * Display that currently owns the system back action, published by system_server and read
     * by the SystemUI hook before a back gesture is handed to ActivityTaskManager.
     */
    const val ACTION_BACK_STATE = PREFIX + "BACK_STATE"
    const val ACTION_GET_BACK_STATE = PREFIX + "GET_BACK_STATE"

    /** Sent back by the SystemUI hook so system_server can tell whether the hook is alive. */
    const val ACTION_BACK_PING = PREFIX + "BACK_PING"


    /** Sent by the launcher entry (Recents task menu) or by the module UI. */
    const val ACTION_OPEN_IN_FREEFORM = PREFIX + "OPEN_IN_FREEFORM"
    const val ACTION_CREATE_WINDOW = PREFIX + "CREATE_WINDOW"
    const val ACTION_CURRENT_TO_WINDOW = PREFIX + "CURRENT_TO_WINDOW"
    const val ACTION_RESET_ALL = PREFIX + "RESET_ALL"
    const val ACTION_GET_STATE = PREFIX + "GET_STATE"
    const val ACTION_STATE = PREFIX + "STATE"
    const val ACTION_UPDATE_CONFIG = PREFIX + "UPDATE_CONFIG"
    const val ACTION_OPEN_APP_LIST = PREFIX + "OPEN_APP_LIST"

    const val EXTRA_COMPONENT = "component"
    const val EXTRA_TASK_ID = "task_id"
    const val EXTRA_USER_ID = "user_id"
    const val EXTRA_CONFIG = "config"
    const val EXTRA_VERSION = "version"
    const val EXTRA_BUILD_TIME = "build_time"
    const val EXTRA_OPEN_COUNT = "open_count"
    const val EXTRA_ACTIVE = "active"
    const val EXTRA_DISPLAY = "display"

    val RECEIVER_ACTIONS = arrayOf(
        ACTION_OPEN_IN_FREEFORM,
        ACTION_CREATE_WINDOW,
        ACTION_CURRENT_TO_WINDOW,
        ACTION_RESET_ALL,
        ACTION_GET_STATE,
        ACTION_UPDATE_CONFIG,
        ACTION_OPEN_APP_LIST,
        ACTION_GET_BACK_STATE,
        ACTION_BACK_PING
    )

    fun isModuleAction(action: String?): Boolean =
        action != null && action.startsWith(PREFIX)

    val moduleVersion: String get() = BuildConfig.VERSION_NAME
    val buildTime: Long get() = BuildConfig.BUILD_TIME
}
