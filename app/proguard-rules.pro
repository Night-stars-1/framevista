# LSPosed reads the entry class from META-INF/xposed/java_init.list.
-keep,allowoptimization class io.github.framevista.module.hook.FrameVistaEntry {
    public <init>();
    public void onPackageReady(io.github.libxposed.api.XposedModuleInterface$PackageReadyParam);
    public boolean onHotReloading(io.github.libxposed.api.XposedModuleInterface$HotReloadingParam);
    public void onHotReloaded(io.github.libxposed.api.XposedModuleInterface$HotReloadedParam);
}

# ZygoteLoader calls these methods when launching the scoped application.
-keep,allowoptimization class io.github.framevista.module.hook.FrameVistaZygiskEntry {
    public static void premain();
    public static void main();
}
