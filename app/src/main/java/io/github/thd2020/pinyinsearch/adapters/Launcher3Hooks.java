package io.github.thd2020.pinyinsearch.adapters;

import android.content.ComponentName;
import android.os.Build;
import android.os.Process;
import android.os.UserHandle;
import android.util.Log;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import io.github.thd2020.pinyinsearch.PinyinSearchModule;
import io.github.thd2020.pinyinsearch.core.PinyinDict;
import io.github.thd2020.pinyinsearch.core.PinyinMatcher;
import java.lang.reflect.Method;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared hooks for unobfuscated AOSP Launcher3 surfaces reused across
 * {@link PixelLauncherAdapter}, {@link LawnchairAdapter}, and {@link Launcher3Adapter}.
 *
 * <p>API 31+ {@code android.app.search.SearchSession} references are isolated in
 * {@link SearchSessionHook} so API 29–30 devices never soft-verify missing framework classes.
 */
final class Launcher3Hooks {
    private static final String TAG = PinyinSearchModule.TAG;

    /** Allows adapters with dedicated app-list ranking to suppress StringMatcher Pinyin mid-call. */
    static final ThreadLocal<Boolean> SUPPRESS_STRING_MATCHER = new ThreadLocal<>();

    private static volatile Object[] cachedAllApps;
    private static final AtomicBoolean stringMatcherHooked = new AtomicBoolean(false);
    private static final AtomicBoolean allAppsStoreHooked = new AtomicBoolean(false);
    private static volatile Method adapterItemAsAppMethod;
    private static volatile boolean adapterItemLookupDone;

    private Launcher3Hooks() {}

    static Object[] getCachedAllApps() {
        return cachedAllApps;
    }

    /**
     * Hooks {@code com.android.launcher3.search.StringMatcherUtility.matches(String, String, StringMatcher)}.
     *
     * <p>Covers AOSP Launcher3, crDroid Home, LineageOS Trebuchet, Lawnchair widget picker,
     * and Pixel Launcher's local fallback path.
     */
    static boolean hookStringMatcherUtility(ClassLoader cl) {
        if (!stringMatcherHooked.compareAndSet(false, true)) {
            return true;
        }
        try {
            Class<?> utilCls = XposedHelpers.findClassIfExists(
                    "com.android.launcher3.search.StringMatcherUtility", cl);
            Class<?> matcherCls = XposedHelpers.findClassIfExists(
                    "com.android.launcher3.search.StringMatcherUtility$StringMatcher", cl);
            if (utilCls == null || matcherCls == null) {
                stringMatcherHooked.set(false);
                return false;
            }
            XposedHelpers.findAndHookMethod(
                    utilCls,
                    "matches",
                    String.class,
                    String.class,
                    matcherCls,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(SUPPRESS_STRING_MATCHER.get())) {
                                return;
                            }
                            if (Boolean.TRUE.equals(param.getResult())) {
                                return;
                            }
                            String query = (String) param.args[0];
                            String target = (String) param.args[1];
                            if (query == null || query.isEmpty() || target == null || target.isEmpty()) {
                                return;
                            }
                            if (!PinyinDict.hasCjk(target)) {
                                return;
                            }
                            int s = PinyinMatcher.score(query, target, false);
                            if (s != PinyinMatcher.NO_MATCH) {
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    });
            return true;
        } catch (Throwable t) {
            stringMatcherHooked.set(false);
            Log.e(TAG, "Failed to hook StringMatcherUtility.matches", t);
            return false;
        }
    }

    /**
     * Captures the latest non-empty {@code AppInfo[]} array from
     * {@code com.android.launcher3.allapps.AllAppsStore.setApps}.
     */
    static boolean hookAllAppsStore(ClassLoader cl) {
        if (!allAppsStoreHooked.compareAndSet(false, true)) {
            return true;
        }
        try {
            Class<?> storeCls = XposedHelpers.findClassIfExists(
                    "com.android.launcher3.allapps.AllAppsStore", cl);
            if (storeCls == null) {
                allAppsStoreHooked.set(false);
                return false;
            }
            XposedBridge.hookAllMethods(storeCls, "setApps", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object[] arr = null;
                    if (param.args.length > 0 && param.args[0] instanceof Object[]) {
                        arr = (Object[]) param.args[0];
                    }
                    if (arr == null) {
                        try {
                            Object m = XposedHelpers.getObjectField(param.thisObject, "mApps");
                            if (m instanceof Object[]) {
                                arr = (Object[]) m;
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (arr == null) {
                        try {
                            Object m = XposedHelpers.callMethod(param.thisObject, "getApps");
                            if (m instanceof Object[]) {
                                arr = (Object[]) m;
                            }
                        } catch (Throwable ignored) {}
                    }
                    // Ignore empty AppInfo[0] updates from secondary stores (e.g. Taskbar)
                    // once the primary launcher AllAppsStore is populated.
                    if (arr != null && (arr.length > 0 || cachedAllApps == null)) {
                        cachedAllApps = arr;
                    }
                }
            });
            return true;
        } catch (Throwable t) {
            allAppsStoreHooked.set(false);
            Log.e(TAG, "Failed to hook AllAppsStore.setApps", t);
            return false;
        }
    }

    /** Installs API 31+ {@code android.app.search.SearchSession} hooks via isolated helper. */
    static boolean hookSearchSessionQuery(ClassLoader cl) {
        if (Build.VERSION.SDK_INT < 31) {
            return false;
        }
        return SearchSessionHook.install();
    }

    /** Constructs a Launcher3 {@code BaseAllAppsAdapter.AdapterItem} via {@code asApp(AppInfo)}. */
    static Object asAdapterAppItem(Object appInfo, ClassLoader cl) {
        if (appInfo == null || cl == null) return null;
        Method m = adapterItemAsAppMethod;
        if (m == null && !adapterItemLookupDone) {
            adapterItemLookupDone = true;
            try {
                Class<?> itemCls = XposedHelpers.findClassIfExists(
                        "com.android.launcher3.allapps.BaseAllAppsAdapter$AdapterItem", cl);
                if (itemCls != null) {
                    for (Method cand : itemCls.getDeclaredMethods()) {
                        if ("asApp".equals(cand.getName()) && cand.getParameterTypes().length == 1) {
                            cand.setAccessible(true);
                            m = cand;
                            adapterItemAsAppMethod = cand;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (m == null) return null;
        try {
            return m.invoke(null, appInfo);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String extractTitle(Object itemInfo) {
        if (itemInfo == null) return null;
        try {
            Object t = XposedHelpers.getObjectField(itemInfo, "title");
            return t != null ? t.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static ComponentName extractComponentName(Object appInfo) {
        if (appInfo == null) return null;
        try {
            Object cn = XposedHelpers.getObjectField(appInfo, "componentName");
            if (cn instanceof ComponentName) {
                return (ComponentName) cn;
            }
        } catch (Throwable ignored) {}
        try {
            Object cn = XposedHelpers.callMethod(appInfo, "getTargetComponent");
            if (cn instanceof ComponentName) {
                return (ComponentName) cn;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    static UserHandle extractUserHandle(Object itemInfo) {
        if (itemInfo == null) return Process.myUserHandle();
        try {
            Object u = XposedHelpers.getObjectField(itemInfo, "user");
            if (u instanceof UserHandle) {
                return (UserHandle) u;
            }
        } catch (Throwable ignored) {}
        return Process.myUserHandle();
    }

    static int getUserId(UserHandle user) {
        if (user == null) return 0;
        try {
            Object id = XposedHelpers.callMethod(user, "getIdentifier");
            if (id instanceof Integer) {
                return (Integer) id;
            }
        } catch (Throwable ignored) {}
        return user.hashCode();
    }

    static final class ScoredAppInfo {
        final Object appInfo;
        final String title;
        final int score;

        ScoredAppInfo(Object appInfo, String title, int score) {
            this.appInfo = appInfo;
            this.title = title;
            this.score = score;
        }
    }

    static final Comparator<ScoredAppInfo> SCORED_APP_INFO_COMPARATOR = new Comparator<ScoredAppInfo>() {
        @Override
        public int compare(ScoredAppInfo a, ScoredAppInfo b) {
            int c = Integer.compare(a.score, b.score);
            if (c != 0) return c;
            return a.title.compareToIgnoreCase(b.title);
        }
    };
}
