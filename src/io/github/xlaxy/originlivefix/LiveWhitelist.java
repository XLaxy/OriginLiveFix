package io.github.xlaxy.originlivefix;

import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * OriginOS 7 实况通知白名单 Hook。
 *
 * <p>Hook 点（已在 PD2436_A_17.2.13.20.W10 / Android 17 上确认存在）：
 * <ul>
 *   <li>system_server: {@code VivoNotificationManagerServiceImpl.isInLiveupdateWhiteList(String)}</li>
 *   <li>SystemUIPlugin: {@code LiveUpdateWhitelistHelper.isInWhitelist(String)}</li>
 *   <li>SystemUIPlugin: {@code VivoSuperXNotificationPolicy.isInLiveUpdateWhitelist(String)}</li>
 *   <li>SystemUIPlugin: {@code VIvoNotificationSettingUtils.isInLiveUpdateWhitelist(String)}</li>
 *   <li>兜底：{@code SuperXUtils.shouldLiveUpdateConvertToIsland} /
 *       {@code SuperXTemplateUtils.isLiveNotification}（白名单缓存被直接读取的版本）</li>
 * </ul>
 *
 * <p>默认放行除系统核心包之外的所有应用；只有已经真正发出可提升通知的应用才会生效，
 * 不会改变普通通知、媒体通知或未声明 POST_PROMOTED_NOTIFICATIONS 的应用。
 */
final class LiveWhitelist {
    private static final String TAG = "OriginLiveFix";

    private static final Set<String> IGNORED_SYSTEM_PKGS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "android",
                    "com.android.systemui",
                    "com.vivo.systemuiplugin",
                    "com.google.android.setupwizard",
                    "com.android.incallui",
                    "com.android.egg"
            )));

    private static final Set<Method> HOOKED_WHITELIST = new HashSet<>();
    private static final Set<Method> HOOKED_CONVERSION = new HashSet<>();
    private static final Set<Method> HOOKED_STYLE = new HashSet<>();
    private static final Set<Method> HOOKED_ASSISTANT = new HashSet<>();
    private static volatile XposedModule sModule;

    /**
     * 原子通知设置页（com.vivo.assistant）的“应用提醒”列表从
     * Settings.Secure.liveupdate_whitelist_pkgs 读取白名单。
     * 这里仅在该进程读取白名单时补充 Bugaoshan 的 release/debug 包名，
     * 不改系统设置、不遍历其它应用；未安装的包会被页面自身的 installed 过滤忽略。
     */
    private static final String[] ASSISTANT_INJECT_PACKAGES = {
            "io.github.the_brotherhood_of_scu.bugaoshan",
            "io.github.the_brotherhood_of_scu.bugaoshan.debug"
    };

    private LiveWhitelist() {
    }

    static boolean shouldAllow(String pkg) {
        if (pkg == null) return false;
        String trimmed = pkg.trim();
        return !trimmed.isEmpty() && !IGNORED_SYSTEM_PKGS.contains(trimmed);
    }

    static void installSystemServer(XposedModule module, ClassLoader cl) {
        sModule = module;
        hookWhitelist(module, cl, "system_server",
                "com.android.server.notification.VivoNotificationManagerServiceImpl",
                "isInLiveupdateWhiteList");
    }

    static void installPlugin(XposedModule module, ClassLoader cl) {
        if (cl == null) return;
        sModule = module;
        boolean helper = hookWhitelist(module, cl, "plugin-helper",
                "com.vivo.systemuiplugin.common.whitelist.LiveUpdateWhitelistHelper",
                "isInWhitelist");
        if (!helper) {
            hookWhitelist(module, cl, "plugin-policy",
                    "com.vivo.systemuiplugin.notification.superx.policy.VivoSuperXNotificationPolicy",
                    "isInLiveUpdateWhitelist");
        }
        hookConversion(module, cl,
                "com.vivo.notification.template.v2.SuperXUtils",
                "shouldLiveUpdateConvertToIsland");
        hookConversion(module, cl,
                "com.vivo.notification.template.v2.SuperXTemplateUtils",
                "isLiveNotification");
        hookPromotedCustomStyle(module, cl);
    }

    static void installSettings(XposedModule module, ClassLoader cl) {
        sModule = module;
        hookWhitelist(module, cl, "settings-utils",
                "com.vivo.systemui.statusbar.notification.settings.utils.VIvoNotificationSettingUtils",
                "isInLiveUpdateWhitelist");
    }

    /**
     * 仅让已安装的 Bugaoshan 出现在原子通知设置页的“应用提醒”列表。
     *
     * 页面读取白名单的类为 com.vivo.cardplugin.obfuscated.us2（LiveUpdateWhitelistReader），
     * 方法 a() 返回 Set&lt;String&gt;。Hook 只在该返回值上追加包名，不修改全局设置，
     * 也不影响其它进程或其它应用。
     */
    static void installAssistant(XposedModule module, ClassLoader cl) {
        if (module == null || cl == null) return;
        sModule = module;
        try {
            Class<?> reader = Class.forName(
                    "com.vivo.cardplugin.obfuscated.us2", false, cl);
            Method target = findMethod(reader, "a");
            if (target == null || target.getParameterCount() != 0
                    || !Set.class.isAssignableFrom(target.getReturnType())) {
                warn("assistant reader missing: us2.a()", null);
                return;
            }
            synchronized (HOOKED_ASSISTANT) {
                if (HOOKED_ASSISTANT.contains(target)) return;
                module.hook(target).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object original = chain.proceed();
                    Set<String> merged = new HashSet<>();
                    if (original instanceof Set) {
                        for (Object item : (Set<?>) original) {
                            if (item instanceof String) merged.add((String) item);
                        }
                    }
                    for (String pkg : ASSISTANT_INJECT_PACKAGES) {
                        merged.add(pkg);
                    }
                    return merged;
                });
                HOOKED_ASSISTANT.add(target);
            }
            info("assistant hook installed: us2.a() inject Bugaoshan");
        } catch (Throwable t) {
            warn("assistant hook unavailable: us2.a()", t);
        }
    }

    /**
     * OriginOS 7 国内版在 SuperXUtils.shouldLiveUpdateConvertToIsland() 中除了实况白名单外，
     * 还要求 SuperXTemplateUtils.isPromotedCustomStyle(sbn) 为 true；该方法只接受
     * ProgressStyle / MetricStyle / 无样式，Bugaoshan 使用的 BigTextStyle 会被拒。
     *
     * 这里仅对已实际被系统提升（isPromotedOngoing）且具备 promotable 特性的通知补充放行，
     * 不影响普通 BigTextStyle 通知；配合上面的白名单 Hook，可让 BigTextStyle 的实况通知
     * 走系统 OngoingStyleHandler 上岛（左图标 + shortCriticalText）。
     */
    private static void hookPromotedCustomStyle(XposedModule module, ClassLoader cl) {
        if (module == null || cl == null) return;
        try {
            Class<?> template = Class.forName(
                    "com.vivo.notification.template.v2.SuperXTemplateUtils", false, cl);
            Class<?> sbn = Class.forName(
                    "android.service.notification.StatusBarNotification", false, cl);
            Class<?> notification = Class.forName("android.app.Notification", false, cl);
            Method target = findMethod(template, "isPromotedCustomStyle", sbn);
            Method getNotification = findMethod(sbn, "getNotification");
            Method getPackage = findMethod(sbn, "getPackageName");
            Method promotable = findMethod(notification, "hasPromotableCharacteristics");
            Method ongoing = findMethod(notification, "isPromotedOngoing");
            if (target == null || getNotification == null || getPackage == null
                    || promotable == null || ongoing == null) {
                warn("style gate missing: SuperXTemplateUtils.isPromotedCustomStyle", null);
                return;
            }
            if (!Modifier.isStatic(target.getModifiers())
                    || (target.getReturnType() != boolean.class
                    && target.getReturnType() != Boolean.class)) {
                warn("style gate signature unexpected: " + target, null);
                return;
            }
            synchronized (HOOKED_STYLE) {
                if (HOOKED_STYLE.contains(target)) return;
                module.hook(target).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object original = chain.proceed();
                    if (Boolean.TRUE.equals(original)) return original;
                    try {
                        Object item = chain.getArg(0);
                        if (!sbn.isInstance(item)) return original;
                        String pkg = (String) getPackage.invoke(item);
                        if (!shouldAllow(pkg)) return original;
                        Object n = getNotification.invoke(item);
                        if (notification.isInstance(n)
                                && Boolean.TRUE.equals(promotable.invoke(n))
                                && Boolean.TRUE.equals(ongoing.invoke(n))) {
                            return Boolean.TRUE;
                        }
                    } catch (Throwable ignored) {
                        // 保持原结果
                    }
                    return original;
                });
                HOOKED_STYLE.add(target);
            }
            info("style hook installed: SuperXTemplateUtils.isPromotedCustomStyle");
        } catch (Throwable t) {
            warn("style hook unavailable: SuperXTemplateUtils.isPromotedCustomStyle", t);
        }
    }

    private static boolean hookWhitelist(XposedModule module, ClassLoader cl, String role,
                                         String className, String methodName) {
        if (module == null || cl == null) return false;
        try {
            Class<?> cls = Class.forName(className, false, cl);
            Method m = findMethod(cls, methodName, String.class);
            if (m == null) {
                warn("method not found [" + role + "]: " + className + "." + methodName, null);
                return false;
            }
            Class<?> ret = m.getReturnType();
            if (ret != boolean.class && ret != Boolean.class) {
                warn("unexpected return type [" + role + "]: " + m, null);
                return false;
            }
            synchronized (HOOKED_WHITELIST) {
                if (HOOKED_WHITELIST.contains(m)) return true;
                module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        Object arg = chain.getArg(0);
                        if (arg instanceof String && shouldAllow((String) arg)) {
                            return Boolean.TRUE;
                        }
                    } catch (Throwable ignored) {
                        // 兜底：Hook 异常时交回原实现
                    }
                    return chain.proceed();
                });
                HOOKED_WHITELIST.add(m);
            }
            info("hook installed [" + role + "]: " + className + "." + methodName);
            return true;
        } catch (Throwable t) {
            warn("hook failed [" + role + "]: " + className + "." + methodName, t);
            return false;
        }
    }

    /**
     * 部分 OriginOS 版本在 shouldLiveUpdateConvertToIsland / isLiveNotification 中直接读取
     * 白名单缓存，绕过 policy 方法；这里在原始结果为 false 时补充一次判定。
     * 保持原结果（含 true/异常）不变，只在国内版且通知本身满足 promoted 条件时补 true。
     */
    private static void hookConversion(XposedModule module, ClassLoader cl,
                                       String className, String methodName) {
        if (module == null || cl == null) return;
        try {
            Class<?> sbn = Class.forName(
                    "android.service.notification.StatusBarNotification", false, cl);
            Class<?> notification = Class.forName("android.app.Notification", false, cl);
            Class<?> utils = Class.forName(className, false, cl);
            Class<?> template = Class.forName(
                    "com.vivo.notification.template.v2.SuperXTemplateUtils", false, cl);
            Class<?> build = Class.forName("android.os.FtBuild", false, cl);
            Method target = findMethod(utils, methodName, sbn);
            Method overseas = findMethod(build, "isOverSeas");
            Method custom = findMethod(template, "isPromotedCustomStyle", sbn);
            Method promotable = findMethod(notification, "hasPromotableCharacteristics");
            Method ongoing = findMethod(notification, "isPromotedOngoing");
            Method getNotification = findMethod(sbn, "getNotification");
            Method getPackage = findMethod(sbn, "getPackageName");
            if (target == null || overseas == null || custom == null || promotable == null
                    || ongoing == null || getNotification == null || getPackage == null) {
                warn("conversion gate missing: " + className + "." + methodName, null);
                return;
            }
            for (Method gate : new Method[]{target, overseas, custom, promotable, ongoing}) {
                if (gate.getReturnType() != boolean.class
                        && gate.getReturnType() != Boolean.class) {
                    warn("conversion gate return type unexpected: " + gate, null);
                    return;
                }
            }
            if (!Modifier.isStatic(target.getModifiers())
                    || !Modifier.isStatic(overseas.getModifiers())
                    || !Modifier.isStatic(custom.getModifiers())
                    || getNotification.getReturnType() != notification
                    || getPackage.getReturnType() != String.class) {
                warn("conversion gate signature unexpected: " + className + "." + methodName, null);
                return;
            }
            synchronized (HOOKED_CONVERSION) {
                if (HOOKED_CONVERSION.contains(target)) return;
                module.hook(target).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object original = chain.proceed();
                    if (!Boolean.FALSE.equals(original)) return original;
                    try {
                        Object item = chain.getArg(0);
                        if (!sbn.isInstance(item)) return original;
                        String pkg = (String) getPackage.invoke(item);
                        if (!shouldAllow(pkg)) return original;
                        if (Boolean.TRUE.equals(overseas.invoke(null))) return original;
                        Object n = getNotification.invoke(item);
                        if (notification.isInstance(n)
                                && Boolean.TRUE.equals(promotable.invoke(n))
                                && Boolean.TRUE.equals(custom.invoke(null, item))
                                && Boolean.TRUE.equals(ongoing.invoke(n))) {
                            return Boolean.TRUE;
                        }
                    } catch (Throwable ignored) {
                        // 未知 ROM API 或判定失败时保持原结果
                    }
                    return original;
                });
                HOOKED_CONVERSION.add(target);
            }
            info("conversion hook installed: " + className + "." + methodName);
        } catch (Throwable t) {
            warn("conversion hook unavailable: " + className + "." + methodName, t);
        }
    }

    private static Method findMethod(Class<?> c, String name, Class<?>... types) {
        for (; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static void info(String msg) {
        Log.i(TAG, msg);
        XposedModule module = sModule;
        if (module != null) {
            try {
                module.log(Log.INFO, TAG, msg);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void warn(String msg, Throwable t) {
        if (t == null) Log.w(TAG, msg);
        else Log.w(TAG, msg, t);
        XposedModule module = sModule;
        if (module != null) {
            try {
                if (t == null) module.log(Log.WARN, TAG, msg);
                else module.log(Log.WARN, TAG, msg, t);
            } catch (Throwable ignored) {
            }
        }
    }
}
