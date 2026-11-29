package io.github.axonex.mifreeform.sys

import android.content.ComponentName

data class StartCmd(
    val component: ComponentName?,
    val userId: Int,
    val taskId: Int
) {
    val canMoveTask: Boolean get() = taskId > 0
    val canStartActivity: Boolean get() = component != null
}
