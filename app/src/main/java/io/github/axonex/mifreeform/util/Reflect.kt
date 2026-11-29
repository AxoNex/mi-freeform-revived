package io.github.axonex.mifreeform.util

import android.os.IBinder
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Minimal reflection helper. Android 17 (LineageOS 24) moved a lot of the internals this
 * module depends on, and none of those symbols are part of the SDK, so every access to a
 * hidden service goes through here instead of through generated AIDL stubs (whose
 * transaction codes would rot with every platform release).
 */
object Reflect {

    fun cls(name: String, cl: ClassLoader? = null): Class<*>? = try {
        Class.forName(name, false, cl)
    } catch (t: Throwable) {
        null
    }

    fun service(name: String): IBinder? = try {
        Class.forName("android.os.ServiceManager", false, null)
            .getMethod("getService", String::class.java)
            .invoke(null, name) as? IBinder
    } catch (t: Throwable) {
        null
    }

    fun asInterface(binder: IBinder?, ifaceName: String): Any? {
        if (binder == null) return null
        try {
            val iface = Class.forName(ifaceName, false, null)
            val direct = iface.methods.firstOrNull {
                it.name == "asInterface" && it.parameterCount == 1 && java.lang.reflect.Modifier.isStatic(it.modifiers)
            }
            if (direct != null) return direct.invoke(null, binder)
        } catch (_: Throwable) {
        }
        return try {
            val stub = Class.forName("$ifaceName\$Stub", false, null)
            stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        } catch (t: Throwable) {
            MLog.w("asInterface($ifaceName) failed: " + t)
            null
        }
    }

    fun field(obj: Any?, name: String): Any? {
        var c: Class<*>? = obj?.javaClass
        while (c != null) {
            try {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                return f.get(obj)
            } catch (ignored: Throwable) {
            }
            c = c.superclass
        }
        return null
    }

    fun intField(obj: Any?, name: String, def: Int = 0): Int = (field(obj, name) as? Int) ?: def

    fun boolField(obj: Any?, name: String, def: Boolean = false): Boolean =
        (field(obj, name) as? Boolean) ?: def

    fun staticField(c: Class<*>, name: String): Any? = try {
        c.getDeclaredField(name).apply { isAccessible = true }.get(null)
    } catch (t: Throwable) {
        null
    }

    fun setField(obj: Any?, name: String, value: Any?): Boolean {
        var c: Class<*>? = obj?.javaClass
        while (c != null) {
            try {
                val f: Field = c.getDeclaredField(name)
                f.isAccessible = true
                f.set(obj, value)
                return true
            } catch (ignored: Throwable) {
            }
            c = c.superclass
        }
        return false
    }

    private fun wrap(p: Class<*>): Class<*> = when (p) {
        java.lang.Boolean.TYPE -> java.lang.Boolean::class.java
        java.lang.Byte.TYPE -> java.lang.Byte::class.java
        java.lang.Character.TYPE -> java.lang.Character::class.java
        java.lang.Short.TYPE -> java.lang.Short::class.java
        Integer.TYPE -> Integer::class.java
        java.lang.Long.TYPE -> java.lang.Long::class.java
        java.lang.Float.TYPE -> java.lang.Float::class.java
        java.lang.Double.TYPE -> java.lang.Double::class.java
        else -> p
    }

    private fun accepts(param: Class<*>, arg: Any?): Boolean {
        if (arg == null) return !param.isPrimitive
        return wrap(param).isInstance(arg)
    }

    private fun findIn(c: Class<*>?, name: String, args: Array<out Any?>, static: Boolean?): Method? {
        var k: Class<*>? = c
        while (k != null) {
            for (m in k.declaredMethods) {
                if (m.name != name || m.parameterCount != args.size) continue
                if (static != null && java.lang.reflect.Modifier.isStatic(m.modifiers) != static) continue
                val types = m.parameterTypes
                var ok = true
                for (i in args.indices) {
                    if (!accepts(types[i], args[i])) {
                        ok = false
                        break
                    }
                }
                if (ok) {
                    m.isAccessible = true
                    return m
                }
            }
            k = k.superclass
        }
        return null
    }

    fun call(obj: Any?, name: String, vararg args: Any?): Any? {
        if (obj == null) return null
        val m = findIn(obj.javaClass, name, args, false) ?: run {
            MLog.w("no method $name/${args.size} on " + obj.javaClass.name)
            return null
        }
        return try {
            m.invoke(obj, *args)
        } catch (t: Throwable) {
            MLog.w("call $name failed: " + (t.cause ?: t))
            null
        }
    }

    fun callStatic(c: Class<*>, name: String, vararg args: Any?): Any? {
        val m = findIn(c, name, args, true) ?: run {
            MLog.w("no static method " + c.name + "." + name + "/" + args.size)
            return null
        }
        return try {
            m.invoke(null, *args)
        } catch (t: Throwable) {
            MLog.w("callStatic " + c.name + "." + name + " failed: " + (t.cause ?: t))
            null
        }
    }

    fun method(c: Class<*>, name: String, vararg types: Class<*>): Method? = try {
        c.getDeclaredMethod(name, *types).apply { isAccessible = true }
    } catch (t: Throwable) {
        null
    }

    fun methodsByName(c: Class<*>, name: String): List<Method> =
        c.declaredMethods.filter { it.name == name }.onEach { it.isAccessible = true }
}
