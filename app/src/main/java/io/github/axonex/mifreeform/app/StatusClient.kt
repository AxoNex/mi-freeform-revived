package io.github.axonex.mifreeform.app

import android.content.Context
import android.content.Intent
import io.github.axonex.mifreeform.util.Const
import io.github.axonex.mifreeform.util.MLog

/**
 * Small helper used by the module UI to talk to the system_server side.
 * Requests are plain broadcasts; system_server resolves them in WindowController.
 */
object StatusClient {

    fun send(context: Context, action: String, configure: (Intent) -> Unit = {}) {
        val intent = Intent(action)
        configure(intent)
        try {
            context.sendBroadcast(intent)
        } catch (t: Throwable) {
            MLog.w("failed to send $action: $t")
        }
    }
}
