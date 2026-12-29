package io.github.thd2020.pinyinsearch.adapters;

import android.app.search.Query;
import android.app.search.SearchContext;
import android.app.search.SearchSession;
import android.app.search.SearchTarget;
import android.app.search.SearchUiManager;
import android.content.ComponentName;
import android.os.Bundle;
import android.os.Process;
import android.os.UserHandle;
import android.util.Log;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import io.github.thd2020.pinyinsearch.PinyinSearchModule;
import io.github.thd2020.pinyinsearch.core.PinyinDict;
import io.github.thd2020.pinyinsearch.core.PinyinMatcher;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Isolated API 31+ hook helper for {@code android.app.search.SearchSession} so API 29–30
 * devices never resolve or soft-verify API 31 framework search classes when loading
 * {@link Launcher3Hooks}.
 */
final class SearchSessionHook {
    private static final String TAG = PinyinSearchModule.TAG;
    private static final int MAX_INJECTED_TARGETS = 5;
    private static final int RESULT_TYPE_EMPTY_DIVIDER = 262144;
    private static final String EXTRA_KEY_IPC_START = "key_ipc_start";

    private static final AtomicBoolean installed = new AtomicBoolean(false);
    private static final Map<Object, Boolean> appSearchSessions =
            Collections.synchronizedMap(new WeakHashMap<Object, Boolean>());

    private SearchSessionHook() {}

    static boolean install() {
        if (!installed.compareAndSet(false, true)) {
            return true;
        }
        try {
            // Track which SearchSession instances request APPLICATION targets (avoid non-app sessions).
            try {
                XposedHelpers.findAndHookMethod(
                        SearchUiManager.class,
                        "createSearchSession",
                        SearchContext.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                Object session = param.getResult();
                                SearchContext sc = (SearchContext) param.args[0];
                                if (session != null && sc != null) {
                                    boolean supportsApps =
                                            (sc.getResultTypes() & SearchTarget.RESULT_TYPE_APPLICATION) != 0;
                                    appSearchSessions.put(session, supportsApps);
                                }
                            }
                        });
            } catch (Throwable t) {
                Log.w(TAG, "SearchUiManager.createSearchSession hook note: " + t.getMessage());
            }

            XposedHelpers.findAndHookMethod(
                    SearchSession.class,
                    "query",
                    Query.class,
                    Executor.class,
                    Consumer.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Boolean supportsApps = appSearchSessions.get(param.thisObject);
                            if (Boolean.FALSE.equals(supportsApps)) {
                                return;
                            }
                            final Query query = (Query) param.args[0];
                            @SuppressWarnings("unchecked")
                            final Consumer<List<SearchTarget>> origCallback =
                                    (Consumer<List<SearchTarget>>) param.args[2];
                            if (query == null || origCallback == null) {
                                return;
                            }
                            final String rawInput = query.getInput();
                            if (rawInput == null || rawInput.trim().isEmpty()) {
                                return;
                            }
                            final PinyinMatcher.Query parsed = PinyinMatcher.parseQuery(rawInput);
                            if (parsed.empty) {
                                return;
                            }

                            param.args[2] = new Consumer<List<SearchTarget>>() {
                                @Override
                                public void accept(List<SearchTarget> targets) {
                                    List<SearchTarget> out = targets;
                                    try {
                                        out = mergePinyinTargets(query, parsed, targets);
                                    } catch (Throwable t) {
                                        Log.w(TAG, "SearchSession Pinyin merge note: " + t.getMessage());
                                    }
                                    origCallback.accept(out);
                                }
                            };
                        }
                    });
            return true;
        } catch (Throwable t) {
            installed.set(false);
            Log.w(TAG, "SearchSession.query hook note: " + t.getMessage());
            return false;
        }
    }

    private static List<SearchTarget> mergePinyinTargets(
            Query query,
            PinyinMatcher.Query parsed,
            List<SearchTarget> nativeTargets
    ) {
        Object[] apps = Launcher3Hooks.getCachedAllApps();
        if (apps == null || apps.length == 0) {
            return nativeTargets;
        }

        // Index AllAppsStore titles by pkg/class/user and score CJK candidates in one pass
        Map<String, String> titleByFullKey = new HashMap<>(apps.length * 2);
        Map<String, String> titleByPkgKey = new HashMap<>(apps.length * 2);
        ArrayList<Launcher3Hooks.ScoredAppInfo> matches = new ArrayList<>();
        for (Object appInfo : apps) {
            if (appInfo == null) continue;
            String title = Launcher3Hooks.extractTitle(appInfo);
            if (title == null || title.isEmpty()) continue;

            ComponentName cn = Launcher3Hooks.extractComponentName(appInfo);
            if (cn != null && cn.getPackageName() != null) {
                int uid = Launcher3Hooks.getUserId(Launcher3Hooks.extractUserHandle(appInfo));
                String pkg = cn.getPackageName();
                String cls = cn.getClassName() != null ? cn.getClassName() : "";
                titleByFullKey.put(pkg + ":" + cls + ":" + uid, title);
                titleByPkgKey.putIfAbsent(pkg + ":" + uid, title);
            }

            if (!PinyinDict.hasCjk(title)) {
                continue;
            }
            int s = PinyinMatcher.score(parsed, title, false);
            if (s != PinyinMatcher.NO_MATCH) {
                matches.add(new Launcher3Hooks.ScoredAppInfo(appInfo, title, s));
            }
        }
        if (matches.isEmpty()) {
            return nativeTargets;
        }
        matches.sort(Launcher3Hooks.SCORED_APP_INFO_COMPARATOR);

        // Index existing application SearchTargets + keep parent apps paired with child shortcuts
        Set<String> existingKeys = new HashSet<>();
        Set<String> leadingAppIds = new HashSet<>();
        int firstAppIdx = -1;
        int afterLeadingAppsIdx = 0;
        boolean inLeadingApps = false;
        boolean leadingNativeIsStrongLiteral = false;

        if (nativeTargets != null) {
            for (int i = 0; i < nativeTargets.size(); i++) {
                SearchTarget st = nativeTargets.get(i);
                if (st == null) continue;
                String layout = st.getLayoutType();
                // Distinguish real installed app icons ("icon") from Play Store fallback rows ("short_icon_row")
                boolean isApp = st.getResultType() == SearchTarget.RESULT_TYPE_APPLICATION
                        && ("icon".equals(layout) || "tall_icon_row".equals(layout));
                String id = st.getId();
                String parentId = st.getParentId();

                if (isApp) {
                    if (firstAppIdx < 0) {
                        firstAppIdx = i;
                        inLeadingApps = true;
                        leadingNativeIsStrongLiteral = isStrongLiteralTarget(
                                parsed, st, titleByFullKey, titleByPkgKey);
                    }
                    if (inLeadingApps) {
                        afterLeadingAppsIdx = i + 1;
                        if (id != null) {
                            leadingAppIds.add(id);
                        }
                    }
                    String pkg = st.getPackageName();
                    int uid = Launcher3Hooks.getUserId(st.getUserHandle());
                    if (pkg != null) {
                        existingKeys.add(pkg + ":" + uid);
                        Bundle ex = st.getExtras();
                        String cls = ex != null ? ex.getString("class") : null;
                        if (cls != null && !cls.isEmpty()) {
                            existingKeys.add(pkg + ":" + cls + ":" + uid);
                        }
                    }
                } else if (inLeadingApps) {
                    if (parentId != null && leadingAppIds.contains(parentId)) {
                        // Keep child shortcuts attached directly under their leading parent app
                        afterLeadingAppsIdx = i + 1;
                    } else if (!"empty_divider".equals(st.getLayoutType())) {
                        inLeadingApps = false;
                    }
                }
            }
        }

        ArrayList<SearchTarget> strongInjected = new ArrayList<>();
        ArrayList<SearchTarget> regularInjected = new ArrayList<>();
        Set<String> addedKeys = new HashSet<>();

        for (Launcher3Hooks.ScoredAppInfo sai : matches) {
            if (strongInjected.size() + regularInjected.size() >= MAX_INJECTED_TARGETS) {
                break;
            }
            ComponentName cn = Launcher3Hooks.extractComponentName(sai.appInfo);
            if (cn == null || cn.getPackageName() == null) {
                continue;
            }
            UserHandle user = Launcher3Hooks.extractUserHandle(sai.appInfo);
            int userId = Launcher3Hooks.getUserId(user);
            String pkg = cn.getPackageName();
            String cls = cn.getClassName() != null ? cn.getClassName() : "";
            String fullKey = pkg + ":" + cls + ":" + userId;
            String pkgKey = pkg + ":" + userId;
            if (existingKeys.contains(fullKey) || existingKeys.contains(pkgKey) || !addedKeys.add(fullKey)) {
                continue;
            }
            SearchTarget target = buildAppSearchTarget(query, pkg, cls, user, userId, sai.score);
            if (target == null) {
                continue;
            }
            if (sai.score <= 4) {
                strongInjected.add(target);
            } else {
                regularInjected.add(target);
            }
        }

        if (strongInjected.isEmpty() && regularInjected.isEmpty()) {
            return nativeTargets;
        }

        boolean hadNative = nativeTargets != null && !nativeTargets.isEmpty();
        SearchTarget prevFirst = hadNative ? nativeTargets.get(0) : null;

        ArrayList<SearchTarget> merged = new ArrayList<>(
                (nativeTargets != null ? nativeTargets.size() : 0)
                        + strongInjected.size()
                        + regularInjected.size());
        if (nativeTargets != null) {
            merged.addAll(nativeTargets);
        }

        if (firstAppIdx < 0) {
            // AiAi returned zero installed apps (only web/Play Store rows): place Pinyin app icons
            // at index 0 above web suggestions, separated by an empty_divider when other rows follow.
            ArrayList<SearchTarget> allInjected = new ArrayList<>(strongInjected.size() + regularInjected.size() + 1);
            allInjected.addAll(strongInjected);
            allInjected.addAll(regularInjected);
            if (hadNative) {
                SearchTarget divider = buildEmptyDividerTarget();
                if (divider != null) {
                    allInjected.add(divider);
                }
            }
            merged.addAll(0, allInjected);
        } else {
            // Preserve Quick Launch (index 0) whenever AiAi's top app is a literal prefix/exact match
            // or the query is a single character.
            int insertAfter = Math.min(afterLeadingAppsIdx, merged.size());
            boolean canPrependStrong = !leadingNativeIsStrongLiteral && parsed.compact.length() >= 2;
            if (!regularInjected.isEmpty()) {
                merged.addAll(insertAfter, regularInjected);
            }
            if (!strongInjected.isEmpty()) {
                int pos = canPrependStrong ? Math.min(firstAppIdx, merged.size()) : Math.min(insertAfter, merged.size());
                merged.addAll(pos, strongInjected);
            }
        }

        // Preserve Pixel Launcher latency telemetry extra if index 0 was replaced.
        if (prevFirst != null && !merged.isEmpty() && merged.get(0) != prevFirst) {
            Bundle oldExtras = prevFirst.getExtras();
            Bundle newExtras = merged.get(0).getExtras();
            if (oldExtras != null && newExtras != null && oldExtras.containsKey(EXTRA_KEY_IPC_START)) {
                newExtras.putLong(EXTRA_KEY_IPC_START, oldExtras.getLong(EXTRA_KEY_IPC_START));
            }
        }
        return merged;
    }

    private static boolean isStrongLiteralTarget(
            PinyinMatcher.Query parsed,
            SearchTarget target,
            Map<String, String> titleByFullKey,
            Map<String, String> titleByPkgKey
    ) {
        String pkg = target.getPackageName();
        if (pkg == null) return false;
        int uid = Launcher3Hooks.getUserId(target.getUserHandle());
        Bundle ex = target.getExtras();
        String cls = ex != null ? ex.getString("class") : null;
        String title = (cls != null && !cls.isEmpty())
                ? titleByFullKey.get(pkg + ":" + cls + ":" + uid)
                : null;
        if (title == null) {
            title = titleByPkgKey.get(pkg + ":" + uid);
        }
        if (title == null || title.isEmpty()) return false;
        int s = PinyinMatcher.score(parsed, title, false);
        return s == 0 || s == 1;
    }

    private static SearchTarget buildEmptyDividerTarget() {
        try {
            return new SearchTarget.Builder(RESULT_TYPE_EMPTY_DIVIDER, "empty_divider", "pinyin_empty_divider")
                    .setPackageName("")
                    .setUserHandle(Process.myUserHandle())
                    .setExtras(new Bundle())
                    .build();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static SearchTarget buildAppSearchTarget(
            Query query,
            String pkg,
            String cls,
            UserHandle user,
            int userId,
            int score
    ) {
        try {
            String id = "APPLICATION:" + userId + ":" + pkg + ":" + cls;
            Bundle extras = new Bundle();
            extras.putString("class", cls);
            if (query != null) {
                extras.putParcelable("input_query", query);
            }
            float normalizedScore = Math.max(0.1f, 1.0f - (score * 0.05f));
            return new SearchTarget.Builder(SearchTarget.RESULT_TYPE_APPLICATION, "icon", id)
                    .setPackageName(pkg)
                    .setUserHandle(user != null ? user : Process.myUserHandle())
                    .setExtras(extras)
                    .setScore(normalizedScore)
                    .build();
        } catch (Throwable t) {
            Log.w(TAG, "buildAppSearchTarget failed: " + t.getMessage());
            return null;
        }
    }
}
