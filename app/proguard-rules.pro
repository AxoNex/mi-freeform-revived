# libxposed API 102 recommended rules (keep the entry class and rewrite the entry list
# if class names are ever obfuscated).
-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}
-adaptresourcefilecontents META-INF/xposed/java_init.list
