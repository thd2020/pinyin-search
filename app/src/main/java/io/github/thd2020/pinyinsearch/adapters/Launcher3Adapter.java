package io.github.thd2020.pinyinsearch.adapters;

import android.app.Application;
import android.content.Context;
import android.util.Log;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import io.github.thd2020.pinyinsearch.PinyinSearchModule;
import io.github.thd2020.pinyinsearch.SearchAdapter;
import io.github.thd2020.pinyinsearch.bridge.BridgeClient;
import io.github.thd2020.pinyinsearch.core.PinyinDict;
import io.github.thd2020.pinyinsearch.core.PinyinMatcher;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Universal fallback adapter for AOSP Launcher3 forks (AOSP Launcher3, LineageOS Trebuchet,
 * crDroid Home, PixelOS, ArrowOS, DerpFest, and any user-scoped Launcher3 derivative).
 *
 * <p>Matches any scoped package that ships {@code com.android.launcher3.search.StringMatcherUtility}.
 */
public final class Launcher3Adapter implements SearchAdapter {
    private static final String TAG = PinyinSearchModule.TAG;
    private static final int AOSP_MAX_RESULTS = 5;

    @Override
    public String id() {
        return "launcher3";
    }

    @Override
    public boolean matches(XC_LoadPackage.LoadPackageParam lpparam) {
        return XposedHelpers.findClassIfExists(
                "com.android.launcher3.search.StringMatcherUtility", lpparam.classLoader) != null;
    }

    @Override
    public void install(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader cl = lpparam.classLoader;
        Launcher3Hooks.hookStringMatcherUtility(cl);
        hookDefaultAppSearchRanking(cl);
        hookWarmUp();
    }

    /**
     * Scores the full {@code List<AppInfo>} passed to {@code DefaultAppSearchAlgorithm.getTitleMatchResult}
     * so Pinyin prefix/initial hits are never dropped by AOSP's early {@code MAX_RESULTS_COUNT = 5}
     * cutoff when earlier-sorted Latin apps or weak mid-string hits fill the first 5 slots.
     */
    private static void hookDefaultAppSearchRanking(final ClassLoader cl) {
        try {
            Class<?> algoCls = XposedHelpers.findClassIfExists(
                    "com.android.launcher3.allapps.search.DefaultAppSearchAlgorithm", cl);
            if (algoCls == null) return;

            XposedBridge.hookAllMethods(algoCls, "getTitleMatchResult", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // Suppress StringMatcher Pinyin during the native pass so literal Latin matches
                    // are never starved out of AOSP's 5-slot cap before we merge & rank all apps.
                    Launcher3Hooks.SUPPRESS_STRING_MATCHER.set(Boolean.TRUE);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Launcher3Hooks.SUPPRESS_STRING_MATCHER.remove();
                    if (param.hasThrowable()) return;
                    Object res = param.getResult();
                    if (!(res instanceof List)) return;
                    List<?> nativeItems = (List<?>) res;

                    List<?> allApps = null;
                    String query = null;
                    for (Object a : param.args) {
                        if (a instanceof List && allApps == null) {
                            allApps = (List<?>) a;
                        } else if (a instanceof String) {
                            query = (String) a;
                        }
                    }
                    if (query == null || query.trim().isEmpty()) return;
                    PinyinMatcher.Query parsed = PinyinMatcher.parseQuery(query);
                    if (parsed.empty) return;

                    if (allApps != null && !allApps.isEmpty()) {
                        ArrayList<Object> merged = mergeFullAppList(allApps, nativeItems, parsed, cl);
                        if (merged != null) {
                            param.setResult(merged);
                            return;
                        }
                    }

                    // Fallback: re-rank nativeItems in place if full-list AdapterItem creation failed
                    if (nativeItems.size() > 1) {
                        ArrayList<Object> reordered = rerankNativeOnly(nativeItems, parsed);
                        if (reordered != null) {
                            param.setResult(reordered);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "DefaultAppSearchAlgorithm ranking hook note: " + t.getMessage());
        }
    }

    private static ArrayList<Object> mergeFullAppList(
            List<?> allApps,
            List<?> nativeItems,
            PinyinMatcher.Query parsed,
            ClassLoader cl
    ) {
        Map<Object, Object> nativeAdapterByApp = new HashMap<>(nativeItems.size() * 2 + 4);
        Map<Object, Integer> nativeOrderByApp = new HashMap<>(nativeItems.size() * 2 + 4);
        for (int i = 0; i < nativeItems.size(); i++) {
            Object adapterItem = nativeItems.get(i);
            Object itemInfo = extractAdapterItemInfo(adapterItem);
            if (itemInfo != null && !nativeAdapterByApp.containsKey(itemInfo)) {
                nativeAdapterByApp.put(itemInfo, adapterItem);
                nativeOrderByApp.put(itemInfo, i);
            }
        }

        ArrayList<RankedCandidate> candidates = new ArrayList<>();
        boolean anyCjkHit = false;
        int idx = 0;
        for (Object appInfo : allApps) {
            if (appInfo == null) continue;
            String title = Launcher3Hooks.extractTitle(appInfo);
            boolean isNative = nativeAdapterByApp.containsKey(appInfo);
            int s = (title != null && !title.isEmpty())
                    ? PinyinMatcher.score(parsed, title, false)
                    : PinyinMatcher.NO_MATCH;

            if (s != PinyinMatcher.NO_MATCH && title != null && PinyinDict.hasCjk(title)) {
                anyCjkHit = true;
            }
            if (s == PinyinMatcher.NO_MATCH) {
                if (!isNative) {
                    idx++;
                    continue;
                }
                // Preserve native-matched app (e.g. diacritics or custom ROM matcher)
                s = 20;
            }
            int natOrder = isNative ? nativeOrderByApp.get(appInfo) : Integer.MAX_VALUE;
            candidates.add(new RankedCandidate(
                    appInfo,
                    nativeAdapterByApp.get(appInfo),
                    title != null ? title : "",
                    s,
                    natOrder,
                    idx++));
        }
        if (!anyCjkHit) {
            return null;
        }

        candidates.sort(RANKED_CANDIDATE_COMPARATOR);
        int cap = Math.max(AOSP_MAX_RESULTS, nativeItems.size());
        int limit = Math.min(cap, candidates.size());
        ArrayList<Object> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            RankedCandidate rc = candidates.get(i);
            Object adapterItem = rc.existingAdapterItem;
            if (adapterItem == null) {
                adapterItem = Launcher3Hooks.asAdapterAppItem(rc.appInfo, cl);
                if (adapterItem == null) {
                    // AdapterItem.asApp not available on this fork; abort full merge & fall back
                    return null;
                }
            }
            out.add(adapterItem);
        }
        return out;
    }

    private static ArrayList<Object> rerankNativeOnly(List<?> items, PinyinMatcher.Query parsed) {
        ArrayList<RankedCandidate> ranked = new ArrayList<>(items.size());
        boolean hasCjk = false;
        for (int i = 0; i < items.size(); i++) {
            Object adapterItem = items.get(i);
            String title = Launcher3Hooks.extractTitle(extractAdapterItemInfo(adapterItem));
            if (title != null && PinyinDict.hasCjk(title)) {
                hasCjk = true;
            }
            int s = title != null ? PinyinMatcher.score(parsed, title, false) : 50;
            if (s == PinyinMatcher.NO_MATCH) s = 50;
            ranked.add(new RankedCandidate(null, adapterItem, title != null ? title : "", s, i, i));
        }
        if (!hasCjk) return null;
        ranked.sort(RANKED_CANDIDATE_COMPARATOR);
        ArrayList<Object> reordered = new ArrayList<>(ranked.size());
        for (RankedCandidate r : ranked) {
            reordered.add(r.existingAdapterItem);
        }
        return reordered;
    }

    private static Object extractAdapterItemInfo(Object adapterItem) {
        if (adapterItem == null) return null;
        try {
            return XposedHelpers.getObjectField(adapterItem, "itemInfo");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void hookWarmUp() {
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Context) {
                                Context ctx = ((Context) param.thisObject).getApplicationContext();
                                BridgeClient.reportActiveAsync(ctx, "launcher3");
                                CjkMediaCache.warmUpAsync(ctx, false, false);
                            }
                        }
                    });
        } catch (Throwable ignored) {}
    }

    private static final class RankedCandidate {
        final Object appInfo;
        final Object existingAdapterItem;
        final String title;
        final int score;
        final int nativeOrder;
        final int origIdx;

        RankedCandidate(Object appInfo, Object existingAdapterItem, String title, int score, int nativeOrder, int origIdx) {
            this.appInfo = appInfo;
            this.existingAdapterItem = existingAdapterItem;
            this.title = title;
            this.score = score;
            this.nativeOrder = nativeOrder;
            this.origIdx = origIdx;
        }
    }

    private static final Comparator<RankedCandidate> RANKED_CANDIDATE_COMPARATOR = new Comparator<RankedCandidate>() {
        @Override
        public int compare(RankedCandidate a, RankedCandidate b) {
            int c = Integer.compare(a.score, b.score);
            if (c != 0) return c;
            c = Integer.compare(a.nativeOrder, b.nativeOrder);
            if (c != 0) return c;
            c = Integer.compare(a.origIdx, b.origIdx);
            if (c != 0) return c;
            return a.title.compareToIgnoreCase(b.title);
        }
    };
}
