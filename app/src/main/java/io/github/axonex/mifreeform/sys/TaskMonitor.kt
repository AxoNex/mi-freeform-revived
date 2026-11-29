package io.github.axonex.mifreeform.sys

import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import io.github.axonex.mifreeform.util.MLog
import io.github.axonex.mifreeform.util.Reflect
import java.lang.reflect.Proxy

/**
 * Subscribes to the platform's own task callbacks (ITaskStackListener) instead of polling.
 * The listener implementation is created from the interface the running platform exposes, so
 * no AIDL stub whose transaction codes rot with every release is needed. Callbacks only mean
 * "something changed": the windows then refresh themselves through the normal task queries.
 */
object TaskMonitor {

    private const val DEBOUNCE_MS = 150L

    private val handler = Handler(Looper.getMainLooper())
    private val refresh = Runnable { WindowController.onSystemTaskEvent() }

    private var registered = false

    @Volatile
    private var listener: Any? = null

    fun start() {
        if (registered) return
        val atm = Sys.iatm
        if (atm == null) {
            MLog.w("task monitor: activity task manager is unavailable")
            return
        }
        val iface = Reflect.cls("android.app.ITaskStackListener")
        if (iface == null) {
            MLog.w("task monitor: ITaskStackListener is unavailable")
            return
        }
        val binder = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code >= 1) {
                    scheduleRefresh()
                    return true
                }
                return super.onTransact(code, data, reply, flags)
            }
        }
        val proxy = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { self, method, args ->
            when (method.name) {
                "asBinder" -> binder
                "toString" -> "MiFreeFormTaskStackListener"
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args?.firstOrNull()
                else -> null
            }
        }
        Reflect.call(atm, "registerTaskStackListener", proxy)
        listener = proxy
        registered = true
        MLog.i("task stack listener registered")
    }

    private fun scheduleRefresh() {
        handler.removeCallbacks(refresh)
        handler.postDelayed(refresh, DEBOUNCE_MS)
    }
}
