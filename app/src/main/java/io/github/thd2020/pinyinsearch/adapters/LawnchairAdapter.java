package io.github.thd2020.pinyinsearch.adapters;

import android.app.Application;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.UserHandle;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import io.github.thd2020.pinyinsearch.PinyinSearchModule;
import io.github.thd2020.pinyinsearch.SearchAdapter;
import io.github.thd2020.pinyinsearch.bridge.BridgeClient;
import io.github.thd2020.pinyinsearch.core.PinyinDict;
import io.github.thd2020.pinyinsearch.core.PinyinMatcher;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Adapter for Lawnchair ({@code app.lawnchair}, {@code .play}, {@code .nightly}, {@code .debug}).
 *
 * <p>Supports Lawnchair 15 &amp; 16 without hardcoded obfuscated names or DexKit:
 * <ol>
 *   <li>Discovers R8-minified {@code AppSearchProvider} dynamically from the {@code SearchAlgorithm}
 *       passed into unobfuscated {@code AllAppsSearchBarController.initialize(...)}, enriching both
 *       normal and fuzzy app search while respecting hidden-app settings (and automatically unlocking
 *       Lawnchair's single-app shortcut results).</li>
 *   <li>When Lawnchair's App Search algorithm ({@code LawnchairAppSearchAlgorithm}) is selected
 *       instead of Local Search, intercepts unobfuscated {@code SearchAlgorithm.doSearch} to merge
 *       Pinyin hits for both fuzzy and normal modes.</li>
 *   <li>Hooks unobfuscated {@code StringMatcherUtility.matches} for widget picker search.</li>
 *   <li>Enriches Lawnchair's {@code ContactsSearchProvider} and {@code FileSearchProvider} SQL
 *       {@code LIKE ?} queries via {@link ContentResolver#query} with cached CJK Pinyin ID hits.</li>
 * </ol>
 */
public final class LawnchairAdapter implements SearchAdapter {
    private static final String TAG = PinyinSearchModule.TAG;
    private static final int MAX_ENRICHED_CONTACT_IDS = 15;
    private static final int MAX_ENRICHED_FILE_IDS = 20;
    private static final int DEFAULT_APP_SEARCH_CAP = 5;

    private static final int RESULT_TYPE_APPLICATION = 1;
    private static final int RESULT_TYPE_SHORTCUT = 2; // SearchTargetCompat.RESULT_TYPE_SHORTCUT (1 << 1)
    private static final String LAYOUT_ICON = "icon";
    private static final String LAYOUT_SMALL_ROW = "short_icon_row";

    private static final Set<Class<?>> HOOKED_PROVIDERS =
            Collections.newSetFromMap(new ConcurrentHashMap<Class<?>, Boolean>());
    private static final Set<Class<?>> HOOKED_FALLBACK_ALGOS =
            Collections.newSetFromMap(new ConcurrentHashMap<Class<?>, Boolean>());
    private static final Set<Class<?>> HOOKED_TARGET_LAYOUT_ALGOS =
            Collections.newSetFromMap(new ConcurrentHashMap<Class<?>, Boolean>());
    private static volatile Field targetResultTypeField;
    private static volatile Field targetLayoutTypeField;
    private static volatile Context appContext;

    @Override
    public String id() {
        return "lawnchair";
    }

    @Override
    public boolean matches(XC_LoadPackage.LoadPackageParam lpparam) {
        String pkg = lpparam.packageName;
        return pkg != null && (pkg.equals("app.lawnchair") || pkg.startsWith("app.lawnchair."));
    }

    @Override
    public void install(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader cl = lpparam.classLoader;
        Launcher3Hooks.hookStringMatcherUtility(cl);
        Launcher3Hooks.hookAllAppsStore(cl);
        hookSearchBarController(cl);
        hookContentResolverEnrichment();
        hookApplicationContext();
    }

    private static void hookApplicationContext() {
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Context) {
                                Context ctx = ((Context) param.thisObject).getApplicationContext();
                                appContext = ctx;
                                BridgeClient.reportActiveAsync(ctx, "lawnchair");
                                CjkMediaCache.warmUpAsync(ctx, true, false);
                            }
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "Lawnchair Application.onCreate hook note: " + t.getMessage());
        }
    }

    /**
     * Anchors on unobfuscated {@code AllAppsSearchBarController.initialize(SearchAlgorithm, ...)}
     * to discover Lawnchair's obfuscated {@code AppSearchProvider} (localSearch) or fall back to
     * {@code SearchAlgorithm.doSearch} (appSearch) at runtime.
     */
    private static void hookSearchBarController(final ClassLoader cl) {
        try {
            Class<?> ctrlCls = XposedHelpers.findClassIfExists(
                    "com.android.launcher3.allapps.search.AllAppsSearchBarController", cl);
            final Class<?> allAppsListCls = XposedHelpers.findClassIfExists(
                    "com.android.launcher3.model.AllAppsList", cl);
            final Class<?> searchCallbackCls = XposedHelpers.findClassIfExists(
                    "com.android.launcher3.search.SearchCallback", cl);
            if (ctrlCls == null || allAppsListCls == null) {
                Log.w(TAG, "AllAppsSearchBarController or AllAppsList not found in Lawnchair");
                return;
            }
            XposedBridge.hookAllMethods(ctrlCls, "initialize", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length == 0 || param.args[0] == null) {
                        return;
                    }
                    if (appContext == null && param.args.length > 1 && param.args[1] instanceof View) {
                        Context ctx = ((View) param.args[1]).getContext();
                        if (ctx != null) {
                            appContext = ctx.getApplicationContext();
                            BridgeClient.reportActiveAsync(appContext, "lawnchair");
                            CjkMediaCache.warmUpAsync(appContext, true, false);
                        }
                    }
                    Object algo = param.args[0];
                    boolean foundProvider = discoverAndHookAppSearchProvider(algo, allAppsListCls);
                    if (!foundProvider && searchCallbackCls != null) {
                        hookFallbackAppSearchAlgorithm(algo.getClass(), searchCallbackCls, cl);
                    }
                    hookSingleAppIconLayout(algo);
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook AllAppsSearchBarController.initialize", t);
        }
    }

    private static boolean discoverAndHookAppSearchProvider(Object searchAlgorithm, Class<?> allAppsListCls) {
        boolean found = false;
        Class<?> cls = searchAlgorithm.getClass();
        while (cls != null && cls != Object.class) {
            Field[] fields = cls.getDeclaredFields();
            for (Field f : fields) {
                if (f.getType().isPrimitive()) continue;
                try {
                    f.setAccessible(true);
                    Object fieldVal = f.get(searchAlgorithm);
                    if (fieldVal == null) continue;
                    Class<?> providerCls = fieldVal.getClass();
                    if (looksLikeAppSearchProvider(providerCls, allAppsListCls)) {
                        hookAppSearchProviderClass(providerCls);
                        found = true;
                    }
                } catch (Throwable ignored) {}
            }
            cls = cls.getSuperclass();
        }
        return found;
    }

    private static boolean looksLikeAppSearchProvider(Class<?> cls, Class<?> allAppsListCls) {
        for (Method m : cls.getDeclaredMethods()) {
            Class<?>[] p = m.getParameterTypes();
            if (p.length == 3
                    && p[0] == Context.class
                    && p[1] == String.class
                    && p[2] == allAppsListCls
                    && List.class.isAssignableFrom(m.getReturnType())) {
                return true;
            }
        }
        return false;
    }

    private static void hookAppSearchProviderClass(Class<?> providerCls) {
        if (!HOOKED_PROVIDERS.add(providerCls)) {
            return;
        }
        int hooked = 0;
        for (Method m : providerCls.getDeclaredMethods()) {
            Class<?>[] p = m.getParameterTypes();
            // Matches both fuzzySearch(List, String, int, Set, String) and normalSearch(List, String, int, Set, String)
            if (p.length == 5
                    && List.class.isAssignableFrom(p[0])
                    && p[1] == String.class
                    && p[2] == int.class
                    && Set.class.isAssignableFrom(p[3])
                    && p[4] == String.class
                    && List.class.isAssignableFrom(m.getReturnType())) {
                XposedBridge.hookMethod(m, new AppSearchMethodHook());
                hooked++;
            }
        }
        Log.i(TAG, "Lawnchair dynamic hook attached to " + providerCls.getName() + " (" + hooked + " search methods)");
    }

    /**
     * Discovers {@code LawnchairSearchAlgorithm.transformSearchResults(List)} on the algorithm's
     * superclass (non-static {@code (List) -> List} methods, zero obfuscated names) so that when a
     * single app result brings quick-action shortcuts, the app itself renders as a normal icon
     * (preserving long-press customize / app info / uninstall actions) while shortcuts stay rows.
     */
    private static void hookSingleAppIconLayout(Object searchAlgorithm) {
        Class<?> cls = searchAlgorithm.getClass().getSuperclass();
        while (cls != null && cls != Object.class) {
            List<Method> candidates = new ArrayList<>();
            for (Method m : cls.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 1
                        && List.class.isAssignableFrom(p[0])
                        && List.class.isAssignableFrom(m.getReturnType())) {
                    candidates.add(m);
                }
            }
            if (!candidates.isEmpty() && candidates.size() <= 4) {
                if (HOOKED_TARGET_LAYOUT_ALGOS.add(cls)) {
                    SingleAppIconHook hook = new SingleAppIconHook();
                    StringBuilder names = new StringBuilder();
                    for (Method m : candidates) {
                        XposedBridge.hookMethod(m, hook);
                        if (names.length() > 0) names.append(',');
                        names.append(m.getName());
                    }
                    Log.i(TAG, "Lawnchair single-app icon hook attached to "
                            + cls.getName() + " (" + names + ")");
                }
                return;
            }
            cls = cls.getSuperclass();
        }
    }

    private static final class SingleAppIconHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!BridgeClient.getConfig(appContext).lawnchairSingleAppIcon) {
                    return;
                }
                if (param.args.length == 0 || !(param.args[0] instanceof List)) {
                    return;
                }
                List<?> targets = (List<?>) param.args[0];
                if (targets.size() < 2) {
                    return;
                }
                if (!ensureTargetCompatFields(targets)) {
                    return;
                }

                Field rtField = targetResultTypeField;
                Field ltField = targetLayoutTypeField;
                boolean hasShortcuts = false;
                boolean hasIconApp = false;
                int rowAppIdx = -1;
                for (int i = 0; i < targets.size(); i++) {
                    Object t = targets.get(i);
                    if (t == null) continue;
                    int rt = rtField.getInt(t);
                    if (rt == RESULT_TYPE_SHORTCUT) {
                        hasShortcuts = true;
                    } else if (rt == RESULT_TYPE_APPLICATION) {
                        Object lt = ltField.get(t);
                        if (LAYOUT_ICON.equals(lt)) {
                            hasIconApp = true;
                        } else if (LAYOUT_SMALL_ROW.equals(lt) && rowAppIdx < 0) {
                            rowAppIdx = i;
                        }
                    }
                }

                if (!hasShortcuts || rowAppIdx < 0) {
                    return;
                }

                if (hasIconApp) {
                    // Lawnchair 16 emits both icon + duplicate row: drop the duplicate app row.
                    try {
                        targets.remove(rowAppIdx);
                    } catch (UnsupportedOperationException uoe) {
                        ArrayList<Object> copy = new ArrayList<>(targets);
                        copy.remove(rowAppIdx);
                        param.args[0] = copy;
                    }
                } else {
                    // Lawnchair 15 (and App Search mode) emits only a row badge: convert back to icon.
                    ltField.set(targets.get(rowAppIdx), LAYOUT_ICON);
                }
            } catch (Throwable t) {
                Log.w(TAG, "Lawnchair single-app icon hook note: " + t.getMessage());
            }
        }
    }

    private static boolean ensureTargetCompatFields(List<?> targets) {
        if (targetResultTypeField != null && targetLayoutTypeField != null) {
            return true;
        }
        Field rtFound = targetResultTypeField;
        Field ltFound = targetLayoutTypeField;
        for (Object item : targets) {
            if (item == null) continue;
            Class<?> cls = item.getClass();
            if (rtFound == null) {
                Field singleInt = null;
                int intCount = 0;
                for (Field f : cls.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (f.getType() == int.class) {
                        singleInt = f;
                        intCount++;
                    }
                }
                if (intCount == 1 && singleInt != null) {
                    singleInt.setAccessible(true);
                    rtFound = singleInt;
                }
            }
            if (ltFound == null) {
                for (Field f : cls.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) continue;
                    try {
                        f.setAccessible(true);
                        Object val = f.get(item);
                        if (LAYOUT_SMALL_ROW.equals(val) || LAYOUT_ICON.equals(val)) {
                            ltFound = f;
                            break;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            if (rtFound != null && ltFound != null) {
                targetResultTypeField = rtFound;
                targetLayoutTypeField = ltFound;
                return true;
            }
        }
        return false;
    }

    /**
     * Fallback hook for Lawnchair's App Search mode ({@code LawnchairAppSearchAlgorithm}) when
     * Local Search is disabled, covering both fuzzy and normal modes without hardcoded names.
     */
    private static void hookFallbackAppSearchAlgorithm(
            Class<?> algoCls,
            final Class<?> searchCallbackCls,
            final ClassLoader cl
    ) {
        if (!HOOKED_FALLBACK_ALGOS.add(algoCls)) {
            return;
        }
        try {
            XposedBridge.hookAllMethods(algoCls, "doSearch", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length < 2
                            || !(param.args[0] instanceof String)
                            || !searchCallbackCls.isInstance(param.args[1])) {
                        return;
                    }
                    final Object origCallback = param.args[1];
                    Object proxy = Proxy.newProxyInstance(
                            cl,
                            new Class<?>[]{searchCallbackCls},
                            new InvocationHandler() {
                                @Override
                                public Object invoke(Object p, Method method, Object[] args) throws Throwable {
                                    if ("onSearchResult".equals(method.getName())
                                            && args != null
                                            && args.length >= 2
                                            && args[0] instanceof String
                                            && args[1] instanceof ArrayList) {
                                        args[1] = mergeFallbackAppResults(
                                                (String) args[0], (ArrayList<?>) args[1], cl);
                                    }
                                    return method.invoke(origCallback, args);
                                }
                            });
                    param.args[1] = proxy;
                }
            });
            Log.i(TAG, "Lawnchair appSearch fallback hook attached to " + algoCls.getName());
        } catch (Throwable t) {
            Log.w(TAG, "Lawnchair appSearch fallback hook note: " + t.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static ArrayList<Object> mergeFallbackAppResults(
            String rawQuery,
            ArrayList<?> nativeItems,
            ClassLoader cl
    ) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) {
            return (ArrayList<Object>) nativeItems;
        }
        PinyinMatcher.Query parsed = PinyinMatcher.parseQuery(rawQuery);
        if (parsed.empty) {
            return (ArrayList<Object>) nativeItems;
        }
        Object[] allApps = Launcher3Hooks.getCachedAllApps();
        if (allApps == null || allApps.length == 0) {
            return (ArrayList<Object>) nativeItems;
        }

        Map<Object, Object> existingByApp = new HashMap<>(nativeItems.size() * 2 + 4);
        Set<String> existingAppKeys = new HashSet<>(nativeItems.size() * 2 + 4);
        int nativeAppCount = 0;
        int lastSearchTargetAppIdx = -1;
        boolean hasSearchTargetApps = false;
        ArrayList<Object> nonAppTail = new ArrayList<>();
        for (int i = 0; i < nativeItems.size(); i++) {
            Object item = nativeItems.get(i);
            Object itemInfo = null;
            try {
                itemInfo = XposedHelpers.getObjectField(item, "itemInfo");
            } catch (Throwable ignored) {}
            ComponentName cn = itemInfo != null ? Launcher3Hooks.extractComponentName(itemInfo) : null;
            if (cn != null) {
                existingByApp.put(itemInfo, item);
                existingAppKeys.add(appIdentityKey(cn, extractUserHandle(itemInfo)));
                nativeAppCount++;
            } else {
                String targetKey = extractSearchAdapterAppKey(item);
                if (targetKey != null) {
                    existingAppKeys.add(targetKey);
                    hasSearchTargetApps = true;
                    lastSearchTargetAppIdx = i;
                    nativeAppCount++;
                }
                nonAppTail.add(item);
            }
        }

        ArrayList<ScoredCandidate> cjkHits = new ArrayList<>();
        for (Object appInfo : allApps) {
            if (appInfo == null) continue;
            String title = Launcher3Hooks.extractTitle(appInfo);
            if (title == null || title.isEmpty() || !PinyinDict.hasCjk(title)) continue;
            ComponentName cn = Launcher3Hooks.extractComponentName(appInfo);
            if (cn != null && existingAppKeys.contains(appIdentityKey(cn, extractUserHandle(appInfo)))) {
                continue;
            }
            int s = PinyinMatcher.score(parsed, title, false);
            if (s != PinyinMatcher.NO_MATCH) {
                cjkHits.add(new ScoredCandidate(appInfo, title, s, Integer.MAX_VALUE));
            }
        }
        if (cjkHits.isEmpty()) {
            return (ArrayList<Object>) nativeItems;
        }

        // Lawnchair 16 LocalSearch returns SearchAdapterItem(SearchTargetCompat) entries instead of
        // AdapterItem.itemInfo; preserve native SearchAdapterItems untouched and insert only
        // missing Pinyin hits right after any native app results (before SPACE / web results).
        if (hasSearchTargetApps || existingByApp.isEmpty()) {
            cjkHits.sort(CANDIDATE_COMPARATOR);
            int remaining = Math.max(1, DEFAULT_APP_SEARCH_CAP - nativeAppCount);
            int addCount = Math.min(remaining, cjkHits.size());
            int insertAt = lastSearchTargetAppIdx + 1;
            ArrayList<Object> out = new ArrayList<>(nativeItems.size() + addCount);
            for (int i = 0; i < insertAt; i++) {
                out.add(nativeItems.get(i));
            }
            for (int i = 0; i < addCount; i++) {
                Object adapterItem = Launcher3Hooks.asAdapterAppItem(cjkHits.get(i).appInfo, cl);
                if (adapterItem != null) {
                    out.add(adapterItem);
                }
            }
            for (int i = insertAt; i < nativeItems.size(); i++) {
                out.add(nativeItems.get(i));
            }
            return out;
        }

        ArrayList<ScoredCandidate> merged = new ArrayList<>(nativeAppCount + cjkHits.size());
        Set<Object> seen = new HashSet<>();
        int idx = 0;
        for (Object item : nativeItems) {
            Object itemInfo = null;
            try {
                itemInfo = XposedHelpers.getObjectField(item, "itemInfo");
            } catch (Throwable ignored) {}
            if (itemInfo == null || !existingByApp.containsKey(itemInfo) || !seen.add(itemInfo)) {
                continue;
            }
            String title = Launcher3Hooks.extractTitle(itemInfo);
            int s = title != null ? PinyinMatcher.score(parsed, title, false) : 20;
            if (s == PinyinMatcher.NO_MATCH) s = 20;
            merged.add(new ScoredCandidate(itemInfo, title != null ? title : "", s, idx++));
        }
        for (ScoredCandidate c : cjkHits) {
            if (seen.add(c.appInfo)) {
                merged.add(c);
            }
        }
        merged.sort(CANDIDATE_COMPARATOR);

        int cap = Math.max(DEFAULT_APP_SEARCH_CAP, nativeAppCount);
        int limit = Math.min(cap, merged.size());
        ArrayList<Object> out = new ArrayList<>(limit + nonAppTail.size());
        for (int i = 0; i < limit; i++) {
            Object appInfo = merged.get(i).appInfo;
            Object adapterItem = existingByApp.get(appInfo);
            if (adapterItem == null) {
                adapterItem = Launcher3Hooks.asAdapterAppItem(appInfo, cl);
            }
            if (adapterItem != null) {
                out.add(adapterItem);
            }
        }
        out.addAll(nonAppTail);
        return out;
    }

    private static String appIdentityKey(ComponentName cn, UserHandle user) {
        String pkg = cn.getPackageName();
        String cls = cn.getClassName();
        int uh = user != null ? user.hashCode() : 0;
        return pkg + "/" + cls + "#" + uh;
    }

    private static UserHandle extractUserHandle(Object obj) {
        if (obj == null) return null;
        try {
            Object u = XposedHelpers.getObjectField(obj, "user");
            if (u instanceof UserHandle) return (UserHandle) u;
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * Extracts {@code pkg/class#userHash} from a Lawnchair {@code SearchAdapterItem} wrapping a
     * {@code SearchTargetCompat} with {@code RESULT_TYPE_APPLICATION}, using only structural types
     * (zero obfuscated names).
     */
    private static String extractSearchAdapterAppKey(Object adapterItem) {
        if (adapterItem == null) return null;
        try {
            for (Field f : adapterItem.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (!Parcelable.class.isAssignableFrom(f.getType())) continue;
                f.setAccessible(true);
                Object target = f.get(adapterItem);
                if (target == null) continue;
                String key = extractTargetCompatAppKey(target);
                if (key != null) return key;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String extractTargetCompatAppKey(Object target) {
        try {
            Class<?> cls = target.getClass();
            Field singleInt = null;
            int intCount = 0;
            Bundle extras = null;
            UserHandle user = null;
            String pkg = null;
            for (Field f : cls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                Class<?> ft = f.getType();
                if (ft == int.class) {
                    singleInt = f;
                    intCount++;
                } else if (ft == Bundle.class) {
                    f.setAccessible(true);
                    Object v = f.get(target);
                    if (v instanceof Bundle) extras = (Bundle) v;
                } else if (ft == UserHandle.class) {
                    f.setAccessible(true);
                    Object v = f.get(target);
                    if (v instanceof UserHandle) user = (UserHandle) v;
                } else if (ft == String.class) {
                    f.setAccessible(true);
                    Object v = f.get(target);
                    if (v instanceof String) {
                        String s = (String) v;
                        if (s.indexOf('.') >= 0 && !LAYOUT_ICON.equals(s) && !LAYOUT_SMALL_ROW.equals(s)) {
                            pkg = s;
                        }
                    }
                }
            }
            if (intCount != 1 || singleInt == null || extras == null || pkg == null) {
                return null;
            }
            singleInt.setAccessible(true);
            if (singleInt.getInt(target) != RESULT_TYPE_APPLICATION) {
                return null;
            }
            String className = extras.getString("class");
            if (className == null || className.isEmpty()) {
                return null;
            }
            int uh = user != null ? user.hashCode() : 0;
            return pkg + "/" + className + "#" + uh;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Suppresses {@code StringMatcherUtility} Pinyin matching during Lawnchair's native pass so
     * literal Latin apps are never starved out of {@code normalSearch}'s {@code take(maxResults)},
     * then merges and ranks Pinyin-matched CJK apps while respecting Lawnchair's hidden-app settings.
     */
    private static final class AppSearchMethodHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            Launcher3Hooks.SUPPRESS_STRING_MATCHER.set(Boolean.TRUE);
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            Launcher3Hooks.SUPPRESS_STRING_MATCHER.remove();
            if (param.hasThrowable()) {
                return;
            }
            try {
                List<?> allApps = (List<?>) param.args[0];
                String rawQuery = (String) param.args[1];
                int maxResults = (Integer) param.args[2];
                Set<?> hiddenApps = (Set<?>) param.args[3];
                String hiddenAppsInSearch = (String) param.args[4];
                if (allApps == null || allApps.isEmpty() || rawQuery == null || rawQuery.trim().isEmpty() || maxResults <= 0) {
                    return;
                }
                PinyinMatcher.Query parsed = PinyinMatcher.parseQuery(rawQuery);
                if (parsed.empty) {
                    return;
                }

                String queryLower = rawQuery.toLowerCase(Locale.getDefault()).trim();
                ArrayList<ScoredCandidate> cjkHits = new ArrayList<>();
                for (Object appInfo : allApps) {
                    if (appInfo == null) continue;
                    String title = Launcher3Hooks.extractTitle(appInfo);
                    if (title == null || title.isEmpty() || !PinyinDict.hasCjk(title)) {
                        continue;
                    }
                    int s = PinyinMatcher.score(parsed, title, false);
                    if (s == PinyinMatcher.NO_MATCH) {
                        continue;
                    }
                    if (!isAppVisibleInSearch(appInfo, title, queryLower, s, hiddenApps, hiddenAppsInSearch)) {
                        continue;
                    }
                    cjkHits.add(new ScoredCandidate(appInfo, title, s, Integer.MAX_VALUE));
                }
                if (cjkHits.isEmpty()) {
                    return;
                }

                List<?> nativeList = (param.getResult() instanceof List)
                        ? (List<?>) param.getResult()
                        : Collections.emptyList();

                ArrayList<ScoredCandidate> merged = new ArrayList<>(nativeList.size() + cjkHits.size());
                Set<Object> seen = new HashSet<>(nativeList.size() * 2 + 8);
                int idx = 0;
                for (Object nativeApp : nativeList) {
                    if (nativeApp == null || !seen.add(nativeApp)) continue;
                    String title = Launcher3Hooks.extractTitle(nativeApp);
                    int s = title != null ? PinyinMatcher.score(parsed, title, false) : 20;
                    if (s == PinyinMatcher.NO_MATCH) {
                        // Matched by Lawnchair's native FuzzySearch or diacritic folding
                        s = 20;
                    }
                    merged.add(new ScoredCandidate(nativeApp, title != null ? title : "", s, idx++));
                }
                for (ScoredCandidate cand : cjkHits) {
                    if (seen.add(cand.appInfo)) {
                        merged.add(cand);
                    }
                }

                merged.sort(CANDIDATE_COMPARATOR);
                int limit = Math.min(maxResults, merged.size());
                ArrayList<Object> out = new ArrayList<>(limit);
                for (int i = 0; i < limit; i++) {
                    out.add(merged.get(i).appInfo);
                }
                param.setResult(out);
            } catch (Throwable t) {
                Log.w(TAG, "Lawnchair AppSearchProvider merge error: " + t.getMessage());
            }
        }
    }

    private static boolean isAppVisibleInSearch(
            Object appInfo,
            String title,
            String queryLower,
            int score,
            Set<?> hiddenApps,
            String hiddenAppsInSearch
    ) {
        if (hiddenApps == null || hiddenApps.isEmpty()) {
            return true;
        }
        if ("on".equals(hiddenAppsInSearch)) {
            return true;
        }
        String compKeyStr = null;
        try {
            Object ck = XposedHelpers.callMethod(appInfo, "toComponentKey");
            if (ck != null) {
                compKeyStr = ck.toString();
            }
        } catch (Throwable ignored) {}
        if (compKeyStr == null) {
            ComponentName cn = Launcher3Hooks.extractComponentName(appInfo);
            UserHandle user = Launcher3Hooks.extractUserHandle(appInfo);
            if (cn != null && user != null) {
                compKeyStr = cn.flattenToString() + "#" + user;
            }
        }
        // Fail closed if hiddenApps is configured and we could not resolve this app's ComponentKey
        if (compKeyStr == null) {
            return false;
        }
        if (!hiddenApps.contains(compKeyStr)) {
            return true;
        }
        if ("if_name_typed".equals(hiddenAppsInSearch)) {
            return title.toLowerCase(Locale.getDefault()).equals(queryLower) || score == 0 || score == 2;
        }
        return false;
    }

    /**
     * Enriches Lawnchair's {@code ContactsSearchProvider} and {@code FileSearchProvider} raw SQL
     * {@code LIKE ?} queries with matching CJK contact/file numeric IDs from {@link CjkMediaCache}.
     */
    private static void hookContentResolverEnrichment() {
        try {
            XposedHelpers.findAndHookMethod(
                    ContentResolver.class,
                    "query",
                    Uri.class,
                    String[].class,
                    String.class,
                    String[].class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(CjkMediaCache.IN_INTERNAL_QUERY.get())) {
                                return;
                            }
                            if (!BridgeClient.getConfig(appContext).mediaSearch) {
                                return;
                            }
                            Uri uri = (Uri) param.args[0];
                            String selection = (String) param.args[2];
                            String[] args = (String[]) param.args[3];
                            if (uri == null || selection == null || args == null || args.length == 0) {
                                return;
                            }
                            ContentResolver resolver = (ContentResolver) param.thisObject;
                            if (ContactsContract.Data.CONTENT_URI.equals(uri)
                                    && "display_name LIKE ?".equals(selection)
                                    && args.length == 1) {
                                String query = stripLikeWildcards(args[0]);
                                if (query != null && !query.isEmpty()) {
                                    String idCsv = findMatchingContactIds(resolver, query);
                                    if (idCsv != null) {
                                        param.args[2] = "(display_name LIKE ? OR contact_id IN (" + idCsv + "))";
                                    }
                                }
                                return;
                            }

                            String uriStr = uri.toString();
                            if (uriStr.startsWith("content://media/external/")) {
                                String likeDataDisplay = "(_data LIKE ? OR _display_name LIKE ?)";
                                String likeDisplayTitle = "(_display_name LIKE ? OR title LIKE ?)";
                                String matchedClause = null;
                                if (selection.startsWith(likeDataDisplay)) {
                                    matchedClause = likeDataDisplay;
                                } else if (selection.startsWith(likeDisplayTitle)) {
                                    matchedClause = likeDisplayTitle;
                                }
                                if (matchedClause != null && args.length >= 2) {
                                    String query = stripLikeWildcards(args[0]);
                                    if (query != null && !query.isEmpty()) {
                                        String idCsv = findMatchingFileIds(appContext, resolver, uriStr, query);
                                        if (idCsv != null) {
                                            String tail = selection.substring(matchedClause.length());
                                            param.args[2] = "(" + matchedClause + " OR _id IN (" + idCsv + "))" + tail;
                                        }
                                    }
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "Lawnchair ContentResolver enrichment hook note: " + t.getMessage());
        }
    }

    private static String stripLikeWildcards(String likeArg) {
        if (likeArg == null) return null;
        int start = 0;
        int end = likeArg.length();
        if (end > 0 && likeArg.charAt(0) == '%') start++;
        if (end > start && likeArg.charAt(end - 1) == '%') end--;
        return likeArg.substring(start, end).trim();
    }

    private static String findMatchingContactIds(ContentResolver resolver, String rawQuery) {
        PinyinMatcher.Query q = PinyinMatcher.parseQuery(rawQuery);
        if (q.empty) return null;
        List<CjkMediaCache.ContactEntry> entries = CjkMediaCache.getCjkContacts(resolver, false);
        if (entries.isEmpty()) return null;

        ArrayList<ScoredId> hits = new ArrayList<>();
        for (CjkMediaCache.ContactEntry e : entries) {
            if (e.numericId <= 0) continue;
            int s = PinyinMatcher.score(q, e.key, false);
            if (s != PinyinMatcher.NO_MATCH) {
                hits.add(new ScoredId(e.numericId, s, e.starred));
            }
        }
        if (hits.isEmpty()) return null;
        hits.sort(SCORED_ID_COMPARATOR);
        return joinTopIds(hits, MAX_ENRICHED_CONTACT_IDS);
    }

    private static int requiredMediaTypeForUri(String uriStr) {
        if (uriStr == null) return -1;
        if (uriStr.contains("/images/")) return MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE;
        if (uriStr.contains("/audio/")) return MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO;
        if (uriStr.contains("/video/")) return MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO;
        return -1;
    }

    private static String findMatchingFileIds(
            Context ctx,
            ContentResolver resolver,
            String uriStr,
            String rawQuery
    ) {
        PinyinMatcher.Query q = PinyinMatcher.parseQuery(rawQuery);
        if (q.empty) return null;
        List<CjkMediaCache.FileEntry> entries = CjkMediaCache.getCjkFiles(ctx, resolver);
        if (entries.isEmpty()) return null;

        int requiredType = requiredMediaTypeForUri(uriStr);
        ArrayList<ScoredId> hits = new ArrayList<>();
        for (CjkMediaCache.FileEntry e : entries) {
            if (e.id <= 0 || e.isHidden) continue;
            if (requiredType >= 0 && e.mediaType != requiredType) continue;
            int s = PinyinMatcher.score(q, e.key, false);
            if (s != PinyinMatcher.NO_MATCH) {
                hits.add(new ScoredId(e.id, s, e.dateAdded));
            }
        }
        if (hits.isEmpty()) return null;
        hits.sort(SCORED_ID_COMPARATOR);
        return joinTopIds(hits, MAX_ENRICHED_FILE_IDS);
    }

    private static String joinTopIds(List<ScoredId> hits, int max) {
        int limit = Math.min(max, hits.size());
        StringBuilder sb = new StringBuilder(limit * 8);
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append(',');
            sb.append(hits.get(i).id);
        }
        return sb.toString();
    }

    private static final class ScoredCandidate {
        final Object appInfo;
        final String title;
        final int score;
        final int nativeOrder;

        ScoredCandidate(Object appInfo, String title, int score, int nativeOrder) {
            this.appInfo = appInfo;
            this.title = title;
            this.score = score;
            this.nativeOrder = nativeOrder;
        }
    }

    private static final Comparator<ScoredCandidate> CANDIDATE_COMPARATOR = new Comparator<ScoredCandidate>() {
        @Override
        public int compare(ScoredCandidate a, ScoredCandidate b) {
            int c = Integer.compare(a.score, b.score);
            if (c != 0) return c;
            c = Integer.compare(a.nativeOrder, b.nativeOrder);
            if (c != 0) return c;
            return a.title.compareToIgnoreCase(b.title);
        }
    };

    private static final class ScoredId {
        final long id;
        final int score;
        final long tieBreaker;

        ScoredId(long id, int score, long tieBreaker) {
            this.id = id;
            this.score = score;
            this.tieBreaker = tieBreaker;
        }
    }

    private static final Comparator<ScoredId> SCORED_ID_COMPARATOR = new Comparator<ScoredId>() {
        @Override
        public int compare(ScoredId a, ScoredId b) {
            int c = Integer.compare(a.score, b.score);
            if (c != 0) return c;
            return Long.compare(b.tieBreaker, a.tieBreaker);
        }
    };
}
