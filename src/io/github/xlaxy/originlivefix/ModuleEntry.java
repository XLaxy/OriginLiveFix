package io.github.xlaxy.originlivefix;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import dalvik.system.BaseDexClassLoader;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

/**
 * OriginLiveFix：OriginOS 7 实况通知白名单解锁模块的入口。
 *
 * <p>只做一件事：让 OriginOS 的实况通知（Android 16 Live Updates / Promoted Ongoing）
 * 白名单判定对第三方应用放行。system_server 只安装白名单 Hook，不初始化任何 UI 代码。
 */
public class ModuleEntry extends XposedModule {
    private static final String TAG = "OriginLiveFix";
    private static final String SYSUI = "com.android.systemui";
    private static final String PLUGIN_PKG = "com.vivo.systemuiplugin";
    private static final String SETTINGS_PKG = "com.android.settings";
    private static final String ASSISTANT_PKG = "com.vivo.assistant";
    private static final String PLUGIN_APK = "SystemUIPlugin";

    private String processName = "";
    private volatile boolean systemServer;
    private volatile boolean dexLoaderHooked;
    private volatile ClassLoader systemUiLoader;
    private final Set<ClassLoader> hookedLoaders =
            Collections.newSetFromMap(new WeakHashMap<>());

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        systemServer = param.isSystemServer()
                || "system".equals(processName)
                || "android".equals(processName)
                || "system_server".equals(processName);
        Log.i(TAG, "module loaded process=" + processName + " systemServer=" + systemServer);
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        systemServer = true;
        info("system_server starting, installing whitelist hook");
        try {
            LiveWhitelist.installSystemServer(this, param.getClassLoader());
        } catch (Throwable t) {
            error("install system_server hook failed", t);
        }
    }

    @Override
    public void onPackageLoaded(PackageLoadedParam param) {
        if (systemServer) return;
        try {
            String pkg = param.getPackageName();
            if (PLUGIN_PKG.equals(pkg)) {
                onPluginLoader(param.getDefaultClassLoader());
            } else if (SYSUI.equals(pkg) && SYSUI.equals(processName)) {
                systemUiLoader = param.getDefaultClassLoader();
                installPluginDexHook();
            } else if (ASSISTANT_PKG.equals(pkg)) {
                LiveWhitelist.installAssistant(this, param.getDefaultClassLoader());
            }
        } catch (Throwable t) {
            error("onPackageLoaded failed", t);
        }
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (systemServer) return;
        try {
            String pkg = param.getPackageName();
            ClassLoader cl = param.getClassLoader();
            if (PLUGIN_PKG.equals(pkg)) {
                onPluginLoader(cl);
                return;
            }
            if (ASSISTANT_PKG.equals(pkg)) {
                LiveWhitelist.installAssistant(this, cl);
                return;
            }
            if (!param.isFirstPackage()) return;
            if (SYSUI.equals(pkg) && SYSUI.equals(processName)) {
                systemUiLoader = cl;
                installPluginDexHook();
                LiveWhitelist.installPlugin(this, cl);
            } else if (SETTINGS_PKG.equals(pkg) || SETTINGS_PKG.equals(processName)) {
                installPluginDexHook();
                LiveWhitelist.installSettings(this, cl);
            }
        } catch (Throwable t) {
            error("onPackageReady failed", t);
        }
    }

    private synchronized void onPluginLoader(ClassLoader cl) {
        if (cl == null) return;
        hookedLoaders.add(cl);
        try {
            LiveWhitelist.installPlugin(this, cl);
            LiveWhitelist.installSettings(this, cl);
        } catch (Throwable t) {
            error("plugin loader install failed", t);
        }
    }

    /**
     * SystemUI / 设置进程通过 BaseDexClassLoader 动态加载 SystemUIPlugin.apk。
     * 捕获该 ClassLoader 后才能对插件里的白名单方法下 Hook。
     */
    private synchronized void installPluginDexHook() {
        if (dexLoaderHooked) return;
        int n = 0;
        for (Constructor<?> ctor : BaseDexClassLoader.class.getDeclaredConstructors()) {
            Class<?>[] ps = ctor.getParameterTypes();
            if (ps.length == 0 || ps[0] != String.class) continue;
            try {
                hook(ctor).setExceptionMode(ExceptionMode.DEFAULT).intercept(chain -> {
                    Object r = chain.proceed();
                    Object dex = chain.getArg(0);
                    if (dex instanceof String && ((String) dex).contains(PLUGIN_APK)) {
                        info("SystemUIPlugin loader created in " + processName + ": " + dex);
                        onPluginLoader((ClassLoader) chain.getThisObject());
                    }
                    return r;
                });
                n++;
            } catch (Throwable t) {
                warn("hook BaseDexClassLoader ctor failed", t);
            }
        }
        dexLoaderHooked = n > 0;
        info("BaseDexClassLoader ctor hooks=" + n + " process=" + processName);
    }

    private void info(String msg) {
        Log.i(TAG, msg);
        try {
            log(Log.INFO, TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    private void warn(String msg, Throwable t) {
        Log.w(TAG, msg, t);
        try {
            if (t == null) log(Log.WARN, TAG, msg);
            else log(Log.WARN, TAG, msg, t);
        } catch (Throwable ignored) {
        }
    }

    private void error(String msg, Throwable t) {
        Log.e(TAG, msg, t);
        try {
            log(Log.ERROR, TAG, msg, t);
        } catch (Throwable ignored) {
        }
    }
}
