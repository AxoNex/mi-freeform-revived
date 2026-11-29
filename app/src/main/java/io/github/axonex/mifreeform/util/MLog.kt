package io.github.axonex.mifreeform.util

object MLog {
    private const val TAG = "MiFreeForm"

    fun i(msg: String) {
        android.util.Log.i(TAG, msg)
    }

    fun w(msg: String) {
        android.util.Log.w(TAG, msg)
    }

    fun e(msg: String, t: Throwable? = null) {
        android.util.Log.e(TAG, msg, t)
    }
}
