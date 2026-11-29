package io.github.axonex.mifreeform

import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import io.github.axonex.mifreeform.hook.HookLauncher
import io.github.axonex.mifreeform.hook.HookSystem
import io.github.axonex.mifreeform.hook.HookSystemUi
import io.github.axonex.mifreeform.util.Const
import io.github.axonex.mifreeform.util.MLog

/**
 * libxposed API 102 entry point. Loaded in system_server and in the Launcher3 process
 * (see META-INF/xposed/java_init.list and scope.list).
 */
class FreeFormModule : XposedModule() {

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        MLog.i("module loaded: " + param.processName + " (system=" + param.isSystemServer + ")")
    }

    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        try {
            HookSystem.install(this, param.classLoader)
        } catch (t: Throwable) {
            MLog.e("failed to install system_server hooks", t)
        }
    }

    override fun onPackageLoaded(param: XposedModuleInterface.PackageLoadedParam) {
        val packageName = param.packageName
        when (packageName) {
            Const.LAUNCHER_PKG, Const.LAUNCHER_PKG_GOOGLE -> try {
                HookLauncher.install(this, param.defaultClassLoader)
            } catch (t: Throwable) {
                MLog.e("failed to install launcher hooks in $packageName", t)
            }

            Const.SYSTEMUI_PKG -> try {
                HookSystemUi.install(this, param.defaultClassLoader)
            } catch (t: Throwable) {
                MLog.e("failed to install SystemUI hooks in $packageName", t)
            }
        }
    }
}
