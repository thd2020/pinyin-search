package io.github.thd2020.pinyinsearch.adapters;

import io.github.thd2020.pinyinsearch.PinyinSearchModule;
import io.github.thd2020.pinyinsearch.SearchAdapter;
import io.github.thd2020.pinyinsearch.bridge.BridgeClient;
import io.github.thd2020.pinyinsearch.core.PinyinDict;
import io.github.thd2020.pinyinsearch.core.PinyinMatcher;
import io.github.thd2020.pinyinsearch.core.SettingsAliases;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.CalendarContract;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.Filter;
import android.widget.ImageView;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * LSPosed hook entry point adding Mandarin Pinyin search across all Pixel Search
 * (rk.android.app.pixelsearch) local search paths, plus fixes for Pixel Search's
 * native app-database duplication and recycled-icon bugs:
 *
 * <ol>
 *   <li>Apps (fuzzy=ON: AppsUtils.getSortedApps, with ASCII-vs-CJK Levenshtein noise fix)</li>
 *   <li>Apps (fuzzy=OFF: AppRepository.getUnblockedList(String, int))</li>
 *   <li>Apps Manager / Blocklist filter (activities.apps.adapter.AppAdapter.getFilter)</li>
 *   <li>Contacts (ContactsUtils.findByContactName, merging native + cached CJK without Latin starvation)</li>
 *   <li>Shortcuts (ShortcutRepository.getAppShortcuts)</li>
 *   <li>Files (StorageUtils.findByFileName, merging native + cached CJK without extension starvation)</li>
 *   <li>Calendar (CalendarUtils.getCalendarEvents)</li>
 *   <li>Settings (SubSettingRepository.get, matching English titles + Chinese aliases)</li>
 *   <li>Search History (SuggestionRepository.get(String, int))</li>
 *   <li>Cold-start background cache warm-up (HomeActivity.onCreate / onResume)</li>
 *   <li>App DB stale-row pruning &amp; reinstall-UID rank migration (Apps2Task.call)</li>
 *   <li>Safe app icon binding &amp; exception fallback (AppView.initApp, AppIconUtils.getIcon)</li>
 * </ol>
 */
public final class PixelSearchAdapter implements SearchAdapter {
    @Override
    public String id() {
        return "pixel-search";
    }

    @Override
    public boolean matches(XC_LoadPackage.LoadPackageParam lpparam) {
        return TARGET_PKG.equals(lpparam.packageName);
    }

    @Override
    public void install(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader cl = lpparam.classLoader;
        initReflection(cl);

        hookAppsFuzzy(cl);
        hookAppsNonFuzzy(cl);
        hookAppsManagerFilter(cl);
        hookContacts(cl);
        hookShortcuts(cl);
        hookFiles(cl);
        hookCalendar(cl);
        hookSettings(cl);
        hookSuggestions(cl);
        hookWarmUp(cl);
        hookAppDatabasePrune(cl);
        hookAppIconLoading(cl);
    }
    private static final String TAG = PinyinSearchModule.TAG;
    private static final String TARGET_PKG = "rk.android.app.pixelsearch";
    private static final int PER_USER_RANGE = 100000;
    private static final int RANK_BLOCKED = -99999;
    private static final int RANK_PINNED = 99999;

    private static final ThreadLocal<Boolean> IN_SHORTCUT_QUERY = new ThreadLocal<>();
    private static final WeakHashMap<ImageView, BoundIconState> BOUND_ICONS = new WeakHashMap<>();
    private static final AtomicLong ICON_LOAD_SEQ = new AtomicLong(0L);
    private static volatile Handler mainHandler;
    private static volatile ExecutorService iconExecutor;

    private static Handler getMainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            Looper looper = Looper.getMainLooper();
            if (looper != null) {
                h = new Handler(looper);
                mainHandler = h;
            }
        }
        return h;
    }

    private static ExecutorService getIconExecutor() {
        ExecutorService exec = iconExecutor;
        if (exec == null) {
            synchronized (PixelSearchAdapter.class) {
                exec = iconExecutor;
                if (exec == null) {
                    exec = Executors.newFixedThreadPool(2, new ThreadFactory() {
                        private final AtomicInteger idx = new AtomicInteger(1);

                        @Override
                        public Thread newThread(Runnable r) {
                            Thread t = new Thread(r, "pixelsearch-icon-" + idx.getAndIncrement());
                            t.setDaemon(true);
                            return t;
                        }
                    });
                    iconExecutor = exec;
                }
            }
        }
        return exec;
    }

    private static volatile WeakReference<Activity> activeHomeActivity;
    private static volatile Context appContext;
    private static volatile Icon cachedPlaceholderIcon;

    // Cached reflection handles into Pixel Search classes (all unobfuscated in v2.4)
    private static volatile Method contactsGetPhonesMethod;
    private static volatile Method contactsGetOtherDataMethod;
    private static volatile Constructor<?> contact2Ctor;
    private static volatile Constructor<?> fileCtor;
    private static volatile Constructor<?> calendarEventCtor;
    private static volatile Constructor<?> prefManagerCtor;
    private static volatile Method prefIncludeHiddenMethod;
    private static volatile Method prefGetFileCountMethod;
    private static volatile Method prefGetIconPackMethod;
    private static volatile Method prefIsAppNameVisibleMethod;
    private static volatile Method appIconUtilsGetIconMethod;
    private static volatile Object appIconCacheObj;
    private static volatile Method appIconCacheGetMethod;
    private static volatile Executor appDbWriteExecutor;

    private static void initReflection(ClassLoader cl) {
        try {
            Class<?> contactsUtilsCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.utils.search.ContactsUtils", cl);
            if (contactsUtilsCls != null) {
                Method mPhones = contactsUtilsCls.getDeclaredMethod(
                        "getPhoneNumbersForContact", ContentResolver.class, String.class);
                mPhones.setAccessible(true);
                contactsGetPhonesMethod = mPhones;

                Method mOther = contactsUtilsCls.getDeclaredMethod(
                        "getOtherDataForContact", ContentResolver.class, String.class);
                mOther.setAccessible(true);
                contactsGetOtherDataMethod = mOther;
            }
        } catch (Throwable t) {
            Log.w(TAG, "ContactsUtils helper reflection note: " + t.getMessage());
        }

        try {
            Class<?> contact2Cls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.database.contact.Contact2", cl);
            if (contact2Cls != null) {
                contact2Ctor = contact2Cls.getConstructor(
                        String.class, String.class, String.class, String.class, String.class, String.class);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Contact2 ctor note: " + t.getMessage());
        }

        try {
            Class<?> fileCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.database.file.File", cl);
            if (fileCls != null) {
                fileCtor = fileCls.getConstructor(
                        long.class, String.class, String.class, int.class, String.class);
            }
        } catch (Throwable t) {
            Log.w(TAG, "File ctor note: " + t.getMessage());
        }

        try {
            Class<?> calEventCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.activities.adapter.calendar.CalendarEvent", cl);
            if (calEventCls != null) {
                calendarEventCtor = calEventCls.getConstructor(
                        String.class, long.class, String.class, long.class);
            }
        } catch (Throwable t) {
            Log.w(TAG, "CalendarEvent ctor note: " + t.getMessage());
        }

        try {
            Class<?> prefCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.manager.PreferenceManager", cl);
            if (prefCls != null) {
                prefManagerCtor = prefCls.getConstructor(Context.class);
                prefIncludeHiddenMethod = prefCls.getMethod("includeHiddenFiles");
                prefGetFileCountMethod = prefCls.getMethod("getFileCount");
                prefGetIconPackMethod = prefCls.getMethod("getIconPack");
                prefIsAppNameVisibleMethod = prefCls.getMethod("isAppNameVisible");
            }
        } catch (Throwable t) {
            Log.w(TAG, "PreferenceManager reflection note: " + t.getMessage());
        }

        try {
            Class<?> appIconUtilsCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.utils.AppIconUtils", cl);
            Class<?> prefCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.manager.PreferenceManager", cl);
            Class<?> appCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.database.app.App", cl);
            if (appIconUtilsCls != null && prefCls != null && appCls != null) {
                appIconUtilsGetIconMethod = appIconUtilsCls.getMethod(
                        "getIcon", Context.class, prefCls, appCls);
                try {
                    Field cacheField = appIconUtilsCls.getDeclaredField("sIconCache");
                    cacheField.setAccessible(true);
                    Object cache = cacheField.get(null);
                    if (cache != null) {
                        appIconCacheObj = cache;
                        appIconCacheGetMethod = cache.getClass().getMethod("get", Object.class);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            Log.w(TAG, "AppIconUtils reflection note: " + t.getMessage());
        }

        try {
            Class<?> appDbCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.database.app.AppDatabase", cl);
            if (appDbCls != null) {
                Field execField = appDbCls.getDeclaredField("databaseWriteExecutor");
                execField.setAccessible(true);
                Object exec = execField.get(null);
                if (exec instanceof Executor) {
                    appDbWriteExecutor = (Executor) exec;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "AppDatabase executor reflection note: " + t.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // 1. Apps (Fuzzy = ON, default): AppsUtils.getSortedApps(String, List, int)
    // -------------------------------------------------------------------------
    private static void hookAppsFuzzy(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "rk.android.app.pixelsearch.utils.search.AppsUtils",
                    cl,
                    "getSortedApps",
                    String.class,
                    List.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            String query = (String) param.args[0];
                            List<?> apps = (List<?>) param.args[1];
                            int count = (Integer) param.args[2];
                            if (query == null || query.trim().isEmpty() || apps == null || apps.isEmpty() || count <= 0) {
                                param.setResult(Collections.emptyList());
                                return;
                            }
                            boolean allowFuzzy = BridgeClient.getConfig(appContext).fuzzyMatching;
                            param.setResult(rankApps(query, apps, count, allowFuzzy, Integer.MAX_VALUE));
                        }
                    });
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook AppsUtils.getSortedApps", t);
        }
    }

    // -------------------------------------------------------------------------
    // 2. Apps (Fuzzy = OFF): AppRepository.getUnblockedList(String, int)
    // -------------------------------------------------------------------------
    private static void hookAppsNonFuzzy(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "rk.android.app.pixelsearch.database.app.AppRepository",
                    cl,
                    "getUnblockedList",
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            String query = (String) param.args[0];
                            int count = (Integer) param.args[1];
                            if (query == null || query.trim().isEmpty() || count <= 0) {
                                return;
                            }
                            Object allObj = XposedHelpers.callMethod(param.thisObject, "getUnblockedList");
                            if (!(allObj instanceof List)) {
                                return;
                            }
                            // Prefix + initials from start (score <= 5), matching non-fuzzy prefix intent
                            param.setResult(rankApps(query, (List<?>) allObj, count, false, 5));
                        }
                    });
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook AppRepository.getUnblockedList(String, int)", t);
        }
    }

    private static List<Object> rankApps(String rawQuery, List<?> apps, int count, boolean allowFuzzy, int maxScore) {
        PinyinMatcher.Query q = PinyinMatcher.parseQuery(rawQuery);
        if (q.empty) return Collections.emptyList();

        // Defensive per-(packageName, userId) deduplication in case auto-refresh is off or
        // a query runs before Apps2Task finishes pruning old-UID rows after a reinstall.
        LinkedHashMap<String, ScoredApp> bestByPkgUser = new LinkedHashMap<>();
        int fallbackKeyCounter = 0;
        for (Object app : apps) {
            if (app == null) continue;
            String name = (String) XposedHelpers.getObjectField(app, "name");
            if (name == null || name.isEmpty()) continue;
            int s = PinyinMatcher.score(q, name, allowFuzzy);
            if (s != PinyinMatcher.NO_MATCH && s <= maxScore) {
                String pkg = (String) XposedHelpers.getObjectField(app, "packageName");
                int uid = XposedHelpers.getIntField(app, "uid");
                long lastLaunched = XposedHelpers.getLongField(app, "last_launched");
                int rank = XposedHelpers.getIntField(app, "rank");
                ScoredApp cand = new ScoredApp(app, name, s, lastLaunched, rank, uid);
                String dedupeKey = pkg != null
                        ? (pkg + "#" + (uid / PER_USER_RANGE))
                        : ("#" + (fallbackKeyCounter++));
                ScoredApp prev = bestByPkgUser.get(dedupeKey);
                if (prev == null || cand.uid > prev.uid) {
                    bestByPkgUser.put(dedupeKey, cand);
                }
            }
        }
        ArrayList<ScoredApp> scored = new ArrayList<>(bestByPkgUser.values());
        scored.sort(SCORED_APP_COMPARATOR);
        int limit = Math.min(count, scored.size());
        ArrayList<Object> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            out.add(scored.get(i).app);
        }
        return out;
    }

    private static final class ScoredApp {
        final Object app;
        final String name;
        final int score;
        final long lastLaunched;
        final int rank;
        final int uid;

        ScoredApp(Object app, String name, int score, long lastLaunched, int rank, int uid) {
            this.app = app;
            this.name = name;
            this.score = score;
            this.lastLaunched = lastLaunched;
            this.rank = rank;
            this.uid = uid;
        }
    }

    private static final Comparator<ScoredApp> SCORED_APP_COMPARATOR = new Comparator<ScoredApp>() {
        @Override
        public int compare(ScoredApp a, ScoredApp b) {
            int c = Integer.compare(a.score, b.score);
            if (c != 0) return c;
            c = Long.compare(b.lastLaunched, a.lastLaunched);
            if (c != 0) return c;
            c = Integer.compare(b.rank, a.rank);
            if (c != 0) return c;
            return a.name.compareToIgnoreCase(b.name);
        }
    };

    // -------------------------------------------------------------------------
    // 3. Apps Manager / Blocklist: activities.apps.adapter.AppAdapter.getFilter
    // -------------------------------------------------------------------------
    private static void hookAppsManagerFilter(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "rk.android.app.pixelsearch.activities.apps.adapter.AppAdapter",
                    cl,
                    "getFilter",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            final Object adapter = param.thisObject;
                            param.setResult(new Filter() {
                                @Override
                                protected FilterResults performFiltering(CharSequence constraint) {
                                    FilterResults results = new FilterResults();
                                    List<?> original;
                                    try {
                                        List<?> raw = (List<?>) XposedHelpers.getObjectField(adapter, "originalApps");
                                        original = raw != null ? new ArrayList<>(raw) : null;
                                    } catch (Throwable t) {
                                        original = null;
                                    }
                                    if (original == null) {
                                        results.count = 0;
                                        results.values = new ArrayList<>();
                                        return results;
                                    }
                                    if (constraint == null || constraint.length() == 0 || constraint.toString().trim().isEmpty()) {
                                        results.count = original.size();
                                        results.values = original;
                                        return results;
                                    }
                                    PinyinMatcher.Query q = PinyinMatcher.parseQuery(constraint.toString());
                                    ArrayList<ScoredApp> matches = new ArrayList<>();
                                    for (Object app : original) {
                                        if (app == null) continue;
                                        String name = (String) XposedHelpers.getObjectField(app, "name");
                                        if (name == null) continue;
                                        int s = PinyinMatcher.score(q, name, false);
                                        if (s != PinyinMatcher.NO_MATCH) {
                                            matches.add(new ScoredApp(app, name, s, 0L, 0, 0));
                                        }
                                    }
                                    matches.sort(SCORED_APP_COMPARATOR);
                                    ArrayList<Object> filtered = new ArrayList<>(matches.size());
                                    for (ScoredApp sa : matches) {
                                        filtered.add(sa.app);
                                    }
                                    results.count = filtered.size();
                                    results.values = filtered;
                                    return results;
                                }

                                @Override
                                protected void publishResults(CharSequence constraint, FilterResults results) {
                                    if (results == null || !(results.values instanceof List)) {
                                        return;
                                    }
                                    XposedHelpers.setObjectField(adapter, "apps", results.values);
                                    XposedHelpers.callMethod(adapter, "notifyDataSetChanged");
                                }
                            });
                        }
                    });
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook activities.apps.adapter.AppAdapter.getFilter", t);
        }
    }

    // -------------------------------------------------------------------------
    // 4. Contacts: ContactsUtils.findByContactName(ContentResolver, String, int)
    // -------------------------------------------------------------------------
    private static void hookContacts(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "rk.android.app.pixelsearch.utils.search.ContactsUtils",
                    cl,
                    "findByContactName",
                    ContentResolver.class,
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            ContentResolver resolver = (ContentResolver) param.args[0];
                            String rawQuery = (String) param.args[1];
                            int max = (Integer) param.args[2];
                            if (resolver == null || rawQuery == null || rawQuery.trim().isEmpty() || max <= 0) {
                                return;
                            }
                            if (!BridgeClient.getConfig(appContext).mediaSearch) {
                                return;
                            }
                            if (contact2Ctor == null) {
                                return;
                            }
                            try {
                                PinyinMatcher.Query q = PinyinMatcher.parseQuery(rawQuery);
                                if (q.empty) return;

                                List<?> nativeList = (param.getResult() instanceof List)
                                        ? (List<?>) param.getResult()
                                        : Collections.emptyList();
                                List<CjkMediaCache.ContactEntry> cjkContacts = CjkMediaCache.getCjkContacts(resolver, true);
                                if (cjkContacts.isEmpty()) {
                                    return;
                                }

                                // Index CJK contact metadata by id for starred/sortKey lookup
                                Map<String, CjkMediaCache.ContactEntry> cjkById = new HashMap<>(cjkContacts.size() * 2);
                                for (CjkMediaCache.ContactEntry e : cjkContacts) {
                                    cjkById.put(e.id, e);
                                }

                                ArrayList<ContactCandidate> candidates = new ArrayList<>(nativeList.size() + 16);
                                Set<String> seenIds = new HashSet<>(nativeList.size() * 2 + 8);
                                boolean phoneLike = isPhoneLike(q.compact);

                                int nativeIdx = 0;
                                for (Object c2 : nativeList) {
                                    if (c2 == null) continue;
                                    String id = (String) XposedHelpers.getObjectField(c2, "contact_id");
                                    String name = (String) XposedHelpers.getObjectField(c2, "name");
                                    if (id != null) seenIds.add(id);
                                    int s = PinyinMatcher.score(q, name != null ? name : "", false);
                                    if (s == PinyinMatcher.NO_MATCH) {
                                        // Matched by phone number, email, or nickname via CONTENT_FILTER_URI
                                        s = phoneLike ? 1 : 6;
                                    }
                                    CjkMediaCache.ContactEntry meta = id != null ? cjkById.get(id) : null;
                                    int starred = meta != null ? meta.starred : 0;
                                    String sortKey = meta != null ? meta.sortKey : (name != null ? name : "");
                                    candidates.add(new ContactCandidate(c2, null, s, starred, sortKey, nativeIdx++));
                                }

                                for (CjkMediaCache.ContactEntry entry : cjkContacts) {
                                    if (seenIds.contains(entry.id)) continue;
                                    int s = PinyinMatcher.score(q, entry.key, false);
                                    if (s != PinyinMatcher.NO_MATCH) {
                                        candidates.add(new ContactCandidate(null, entry, s, entry.starred, entry.sortKey, Integer.MAX_VALUE));
                                    }
                                }

                                if (candidates.isEmpty()) {
                                    return;
                                }

                                candidates.sort(CONTACT_CANDIDATE_COMPARATOR);

                                ArrayList<Object> merged = new ArrayList<>(Math.min(max, candidates.size()));
                                for (ContactCandidate cand : candidates) {
                                    if (merged.size() >= max) break;
                                    if (cand.existing != null) {
                                        merged.add(cand.existing);
                                    } else {
                                        Object hydrated = hydrateContact(resolver, cand.entry);
                                        if (hydrated != null) {
                                            merged.add(hydrated);
                                        }
                                    }
                                }
                                param.setResult(merged);
                            } catch (Throwable t) {
                                Log.w(TAG, "Contacts Pinyin merge error: " + t.getMessage());
                            }
                        }
                    });
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook ContactsUtils.findByContactName", t);
        }
    }

    private static Object hydrateContact(ContentResolver resolver, CjkMediaCache.ContactEntry entry) {
        try {
            List<?> phones = null;
            if (contactsGetPhonesMethod != null) {
                phones = (List<?>) contactsGetPhonesMethod.invoke(null, resolver, entry.id);
            }
            if (phones == null || phones.isEmpty()) {
                return null;
            }
            String firstPhone = String.valueOf(phones.get(0));
            String otherJson = "[]";
            if (contactsGetOtherDataMethod != null) {
                Object arr = contactsGetOtherDataMethod.invoke(null, resolver, entry.id);
                if (arr != null) otherJson = arr.toString();
            }
            String label = !TextUtils.isEmpty(entry.displayName)
                    ? String.valueOf(entry.displayName.charAt(0))
                    : "";
            return contact2Ctor.newInstance(
                    entry.id,
                    entry.displayName,
                    firstPhone,
                    label,
                    entry.photoUri,
                    otherJson
            );
        } catch (Throwable t) {
            Log.w(TAG, "hydrateContact failed for id=" + entry.id + ": " + t.getMessage());
            return null;
        }
    }

    private static boolean isPhoneLike(String s) {
        if (s == null || s.isEmpty()) return false;
        int digits = 0;
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                digits++;
            } else if (c != '+' && c != '-' && c != '(' && c != ')') {
                return false;
            }
        }
        return digits >= 2;
    }

    private static final class ContactCandidate {
        final Object existing;
        final CjkMediaCache.ContactEntry entry;
        final int score;
        final int starred;
        final String sortKey;
        final int nativeOrder;

        ContactCandidate(Object existing, CjkMediaCache.ContactEntry entry, int score, int starred, String sortKey, int nativeOrder) {
            this.existing = existing;
            this.entry = entry;
            this.score = score;
            this.starred = starred;
            this.sortKey = sortKey != null ? sortKey : "";
            this.nativeOrder = nativeOrder;
        }
    }

    private static final Comparator<ContactCandidate> CONTACT_CANDIDATE_COMPARATOR = new Comparator<ContactCandidate>() {
        @Override
        public int compare(ContactCandidate a, ContactCandidate b) {
            int c = Integer.compare(a.score, b.score);
            if (c != 0) return c;
            c = Integer.compare(b.starred, a.starred);
            if (c != 0) return c;
            c = a.sortKey.compareToIgnoreCase(b.sortKey);
            if (c != 0) return c;
            return Integer.compare(a.nativeOrder, b.nativeOrder);
        }
    };

    // -------------------------------------------------------------------------
    // 5. Shortcuts: ShortcutRepository.getAppShortcuts(String) + write invalidators
    // -------------------------------------------------------------------------
    private static void hookShortcuts(ClassLoader cl) {
        try {
            Class<?> repoCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.database.shortcuts.ShortcutRepository", cl);
            if (repoCls == null) return;

            XposedHelpers.findAndHookMethod(
                    repoCls,
                    "getAppShortcuts",
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(IN_SHORTCUT_QUERY.get())) {
                                return;
                            }
                            String rawQuery = (String) param.args[0];
                            if (rawQuery == null || rawQuery.trim().isEmpty()) {
                                return;
                            }
                            PinyinMatcher.Query q = PinyinMatcher.parseQuery(rawQuery);
                            if (q.empty) return;

                            List<?> all = PixelSearchRepoCache.getShortcuts(param.thisObject, IN_SHORTCUT_QUERY);
                            ArrayList<ScoredShortcut> scored = new ArrayList<>();
                            for (Object sc : all) {
                                if (sc == null) continue;
                                String name = (String) XposedHelpers.getObjectField(sc, "name");
                                String appName = (String) XposedHelpers.getObjectField(sc, "appName");
                                int s1 = name != null ? PinyinMatcher.score(q, name, false) : PinyinMatcher.NO_MATCH;
                                int s2 = appName != null ? PinyinMatcher.score(q, appName, false) : PinyinMatcher.NO_MATCH;
                                int best = minValidScore(s1, s2);
                                if (best != PinyinMatcher.NO_MATCH) {
                                    scored.add(new ScoredShortcut(
                                            sc,
                                            appName != null ? appName : "",
                                            name != null ? name : "",
                                            best));
                                }
                            }
                            scored.sort(SCORED_SHORTCUT_COMPARATOR);
                            ArrayList<Object> out = new ArrayList<>(scored.size());
                            for (ScoredShortcut ss : scored) {
                                out.add(ss.shortcut);
                            }
                            param.setResult(out);
                        }
                    });

            XC_MethodHook invalidator = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    PixelSearchRepoCache.invalidateShortcuts();
                }
            };
            Class<?> daoImplCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.database.shortcuts.ShortcutDao_Impl", cl);
            Class<?> invalidateTarget = daoImplCls != null ? daoImplCls : repoCls;
            for (String m : new String[]{"insert", "insertAll", "update", "clear", "remove", "removeById"}) {
                XposedBridge.hookAllMethods(invalidateTarget, m, invalidator);
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook ShortcutRepository", t);
        }
    }

    private static final class ScoredShortcut {
        final Object shortcut;
        final String appName;
        final String name;
        final int score;

        ScoredShortcut(Object shortcut, String appName, String name, int score) {
            this.shortcut = shortcut;
            this.appName = appName;
            this.name = name;
            this.score = score;
        }
    }

    private static final Comparator<ScoredShortcut> SCORED_SHORTCUT_COMPARATOR = new Comparator<ScoredShortcut>() {
        @Override
        public int compare(ScoredShortcut a, ScoredShortcut b) {
            int c = Integer.compare(a.score, b.score);
            if (c != 0) return c;
            c = b.appName.compareToIgnoreCase(a.appName);
            if (c != 0) return c;
            return b.name.compareToIgnoreCase(a.name);
        }
    };

    // -------------------------------------------------------------------------
    // 6. Files: StorageUtils.findByFileName(Context, ContentResolver, String)
    // -------------------------------------------------------------------------
    private static void hookFiles(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "rk.android.app.pixelsearch.utils.search.StorageUtils",
                    cl,
                    "findByFileName",
                    Context.class,
                    ContentResolver.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Context context = (Context) param.args[0];
                            ContentResolver resolver = (ContentResolver) param.args[1];
                            String rawQuery = (String) param.args[2];
                            if (context == null || rawQuery == null || rawQuery.trim().isEmpty() || fileCtor == null) {
                                return;
                            }
                            if (!BridgeClient.getConfig(context).mediaSearch) {
                                return;
                            }
                            try {
                                PinyinMatcher.Query q = PinyinMatcher.parseQuery(rawQuery);
                                if (q.empty) return;

                                boolean includeHidden = false;
                                int maxCount = 5;
                                if (prefManagerCtor != null && prefIncludeHiddenMethod != null && prefGetFileCountMethod != null) {
                                    Object pm = prefManagerCtor.newInstance(context);
                                    includeHidden = Boolean.TRUE.equals(prefIncludeHiddenMethod.invoke(pm));
                                    Object fc = prefGetFileCountMethod.invoke(pm);
                                    if (fc instanceof Integer && (Integer) fc > 0) {
                                        maxCount = (Integer) fc;
                                    }
                                }

                                List<?> nativeList = (param.getResult() instanceof List)
                                        ? (List<?>) param.getResult()
                                        : Collections.emptyList();
                                List<CjkMediaCache.FileEntry> cjkFiles = CjkMediaCache.getCjkFiles(context, resolver);
                                if (cjkFiles.isEmpty()) {
                                    return;
                                }

                                Map<Long, CjkMediaCache.FileEntry> cjkById = new HashMap<>(Math.min(cjkFiles.size() * 2, 16384));
                                for (CjkMediaCache.FileEntry fe : cjkFiles) {
                                    cjkById.put(fe.id, fe);
                                }

                                ArrayList<FileCandidate> candidates = new ArrayList<>(nativeList.size() + 16);
                                Set<Long> seenIds = new HashSet<>(nativeList.size() * 2 + 8);

                                for (Object f : nativeList) {
                                    if (f == null) continue;
                                    long id = XposedHelpers.getLongField(f, "id");
                                    String name = (String) XposedHelpers.getObjectField(f, "name");
                                    String path = (String) XposedHelpers.getObjectField(f, "path");
                                    seenIds.add(id);
                                    int s = PinyinMatcher.score(q, name != null ? name : "", false);
                                    if (s == PinyinMatcher.NO_MATCH) {
                                        s = 15;
                                    }
                                    CjkMediaCache.FileEntry fe = cjkById.get(id);
                                    long dateSec = fe != null ? fe.dateAdded : safeLastModifiedSec(path);
                                    candidates.add(new FileCandidate(f, null, s, dateSec));
                                }

                                for (CjkMediaCache.FileEntry fe : cjkFiles) {
                                    if (!includeHidden && fe.isHidden) continue;
                                    if (seenIds.contains(fe.id)) continue;
                                    int s = PinyinMatcher.score(q, fe.key, false);
                                    if (s != PinyinMatcher.NO_MATCH) {
                                        candidates.add(new FileCandidate(null, fe, s, fe.dateAdded));
                                    }
                                }

                                if (candidates.isEmpty()) {
                                    return;
                                }

                                candidates.sort(FILE_CANDIDATE_COMPARATOR);

                                int limit = Math.min(maxCount, candidates.size());
                                ArrayList<Object> merged = new ArrayList<>(limit);
                                for (int i = 0; i < candidates.size() && merged.size() < maxCount; i++) {
                                    FileCandidate fc = candidates.get(i);
                                    if (fc.existing != null) {
                                        merged.add(fc.existing);
                                    } else {
                                        CjkMediaCache.FileEntry fe = fc.entry;
                                        try {
                                            merged.add(fileCtor.newInstance(
                                                    fe.id, fe.displayName, fe.mime, fe.mediaType, fe.path));
                                        } catch (Throwable ignored) {}
                                    }
                                }
                                param.setResult(merged);
                            } catch (Throwable t) {
                                Log.w(TAG, "Files Pinyin merge error: " + t.getMessage());
                            }
                        }
                    });
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook StorageUtils.findByFileName", t);
        }
    }

    private static long safeLastModifiedSec(String path) {
        if (path == null || path.isEmpty()) return 0L;
        try {
            return new java.io.File(path).lastModified() / 1000L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static final class FileCandidate {
        final Object existing;
        final CjkMediaCache.FileEntry entry;
        final int score;
        final long dateAdded;

        FileCandidate(Object existing, CjkMediaCache.FileEntry entry, int score, long dateAdded) {
            this.existing = existing;
            this.entry = entry;
            this.score = score;
            this.dateAdded = dateAdded;
        }
    }

    private static final Comparator<FileCandidate> FILE_CANDIDATE_COMPARATOR = new Comparator<FileCandidate>() {
        @Override
        public int compare(FileCandidate a, FileCandidate b) {
            int c = Integer.compare(a.score, b.score);
            if (c != 0) return c;
            return Long.compare(b.dateAdded, a.dateAdded);
        }
    };

    // -------------------------------------------------------------------------
    // 7. Calendar: CalendarUtils.getCalendarEvents(ContentResolver, String)
    // -------------------------------------------------------------------------
    private static void hookCalendar(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "rk.android.app.pixelsearch.utils.CalendarUtils",
                    cl,
                    "getCalendarEvents",
                    ContentResolver.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            ContentResolver resolver = (ContentResolver) param.args[0];
                            String rawQuery = (String) param.args[1];
                            if (resolver == null || rawQuery == null || rawQuery.trim().isEmpty() || calendarEventCtor == null) {
                                return;
                            }
                            PinyinMatcher.Query q = PinyinMatcher.parseQuery(rawQuery);
                            if (q.empty) return;

                            Cursor c = null;
                            try {
                                c = resolver.query(
                                        CalendarContract.Events.CONTENT_URI,
                                        new String[]{"title", "dtstart", "eventLocation", "_id"},
                                        "dtstart >= ?",
                                        new String[]{String.valueOf(System.currentTimeMillis())},
                                        "dtstart ASC"
                                );
                                ArrayList<ScoredEvent> matches = new ArrayList<>();
                                if (c != null) {
                                    while (c.moveToNext()) {
                                        String title = c.getString(0);
                                        if (title == null || title.isEmpty()) continue;
                                        int s = PinyinMatcher.score(q, title, false);
                                        if (s != PinyinMatcher.NO_MATCH) {
                                            long dtStart = c.getLong(1);
                                            String loc = c.getString(2);
                                            long eventId = c.getLong(3);
                                            matches.add(new ScoredEvent(title, dtStart, loc, eventId, scoreTier(s)));
                                        }
                                    }
                                }
                                matches.sort(SCORED_EVENT_COMPARATOR);
                                int limit = Math.min(5, matches.size());
                                ArrayList<Object> out = new ArrayList<>(limit);
                                for (int i = 0; i < limit; i++) {
                                    ScoredEvent e = matches.get(i);
                                    out.add(calendarEventCtor.newInstance(e.title, e.startTime, e.location, e.eventId));
                                }
                                param.setResult(out);
                            } catch (SecurityException se) {
                                // Fall back to original
                            } catch (Throwable t) {
                                Log.w(TAG, "Calendar Pinyin query error: " + t.getMessage());
                            } finally {
                                if (c != null) {
                                    try {
                                        c.close();
                                    } catch (Throwable ignored) {}
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook CalendarUtils.getCalendarEvents", t);
        }
    }

    private static int scoreTier(int score) {
        if (score <= 5) return 0;
        if (score <= 8) return 1;
        return 2;
    }

    private static final class ScoredEvent {
        final String title;
        final long startTime;
        final String location;
        final long eventId;
        final int tier;

        ScoredEvent(String title, long startTime, String location, long eventId, int tier) {
            this.title = title;
            this.startTime = startTime;
            this.location = location;
            this.eventId = eventId;
            this.tier = tier;
        }
    }

    private static final Comparator<ScoredEvent> SCORED_EVENT_COMPARATOR = new Comparator<ScoredEvent>() {
        @Override
        public int compare(ScoredEvent a, ScoredEvent b) {
            int c = Integer.compare(a.tier, b.tier);
            if (c != 0) return c;
            return Long.compare(a.startTime, b.startTime);
        }
    };

    // -------------------------------------------------------------------------
    // 8. Settings: SubSettingRepository.get(String) + Chinese alias matching
    // -------------------------------------------------------------------------
    private static void hookSettings(ClassLoader cl) {
        try {
            Class<?> repoCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.database.settings.SubSettingRepository", cl);
            if (repoCls == null) return;

            XposedHelpers.findAndHookMethod(
                    repoCls,
                    "get",
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            String rawQuery = (String) param.args[0];
                            if (rawQuery == null || rawQuery.trim().isEmpty()) {
                                return;
                            }
                            PinyinMatcher.Query q = PinyinMatcher.parseQuery(rawQuery);
                            if (q.empty) return;

                            List<?> all = PixelSearchRepoCache.getSettings(param.thisObject);
                            ArrayList<ScoredSetting> matches = new ArrayList<>();
                            for (Object sub : all) {
                                if (sub == null) continue;
                                String name = (String) XposedHelpers.getObjectField(sub, "name");
                                String action = (String) XposedHelpers.getObjectField(sub, "action");
                                int best = name != null ? PinyinMatcher.score(q, name, false) : PinyinMatcher.NO_MATCH;
                                String[] aliases = SettingsAliases.getAliases(action);
                                if (aliases != null) {
                                    for (String alias : aliases) {
                                        int as = PinyinMatcher.score(q, alias, false);
                                        best = minValidScore(best, as);
                                    }
                                }
                                if (best != PinyinMatcher.NO_MATCH) {
                                    matches.add(new ScoredSetting(sub, name != null ? name : "", best));
                                }
                            }
                            matches.sort(SCORED_SETTING_COMPARATOR);
                            int limit = Math.min(5, matches.size());
                            ArrayList<Object> out = new ArrayList<>(limit);
                            for (int i = 0; i < limit; i++) {
                                out.add(matches.get(i).setting);
                            }
                            param.setResult(out);
                        }
                    });

            XC_MethodHook invalidator = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    PixelSearchRepoCache.invalidateSettings();
                }
            };
            Class<?> daoImplCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.database.settings.SubSettingDao_Impl", cl);
            Class<?> invalidateTarget = daoImplCls != null ? daoImplCls : repoCls;
            for (String m : new String[]{"insert", "insertAll", "update", "clear", "remove"}) {
                XposedBridge.hookAllMethods(invalidateTarget, m, invalidator);
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook SubSettingRepository", t);
        }
    }

    private static final class ScoredSetting {
        final Object setting;
        final String name;
        final int score;

        ScoredSetting(Object setting, String name, int score) {
            this.setting = setting;
            this.name = name;
            this.score = score;
        }
    }

    private static final Comparator<ScoredSetting> SCORED_SETTING_COMPARATOR = new Comparator<ScoredSetting>() {
        @Override
        public int compare(ScoredSetting a, ScoredSetting b) {
            int c = Integer.compare(a.score, b.score);
            if (c != 0) return c;
            return a.name.compareToIgnoreCase(b.name);
        }
    };

    // -------------------------------------------------------------------------
    // 9. Search History: SuggestionRepository.get(String, int)
    // -------------------------------------------------------------------------
    private static void hookSuggestions(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "rk.android.app.pixelsearch.database.suggestion.SuggestionRepository",
                    cl,
                    "get",
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            String rawQuery = (String) param.args[0];
                            int count = (Integer) param.args[1];
                            if (rawQuery == null || rawQuery.trim().isEmpty() || count <= 0) {
                                return;
                            }
                            PinyinMatcher.Query q = PinyinMatcher.parseQuery(rawQuery);
                            if (q.empty) return;

                            Object allObj = XposedHelpers.callMethod(param.thisObject, "getAll");
                            if (!(allObj instanceof List)) return;

                            ArrayList<ScoredSuggestion> matches = new ArrayList<>();
                            for (Object sug : (List<?>) allObj) {
                                if (sug == null) continue;
                                String title = (String) XposedHelpers.getObjectField(sug, "title");
                                if (title == null || title.isEmpty()) continue;
                                int s = PinyinMatcher.score(q, title, false);
                                // Match native prefix-only LIKE ? || '%' intent so history doesn't starve Google autocomplete
                                if (s != PinyinMatcher.NO_MATCH && s <= 5) {
                                    long time = XposedHelpers.getLongField(sug, "time");
                                    int tier = (s <= 1) ? 0 : 1;
                                    matches.add(new ScoredSuggestion(sug, tier, time));
                                }
                            }
                            matches.sort(SCORED_SUGGESTION_COMPARATOR);
                            int limit = Math.min(count, matches.size());
                            ArrayList<Object> out = new ArrayList<>(limit);
                            for (int i = 0; i < limit; i++) {
                                out.add(matches.get(i).suggestion);
                            }
                            param.setResult(out);
                        }
                    });
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook SuggestionRepository.get(String, int)", t);
        }
    }

    private static final class ScoredSuggestion {
        final Object suggestion;
        final int tier;
        final long time;

        ScoredSuggestion(Object suggestion, int tier, long time) {
            this.suggestion = suggestion;
            this.tier = tier;
            this.time = time;
        }
    }

    private static final Comparator<ScoredSuggestion> SCORED_SUGGESTION_COMPARATOR = new Comparator<ScoredSuggestion>() {
        @Override
        public int compare(ScoredSuggestion a, ScoredSuggestion b) {
            int c = Integer.compare(a.tier, b.tier);
            if (c != 0) return c;
            return Long.compare(b.time, a.time);
        }
    };

    // -------------------------------------------------------------------------
    // 10. Cold-start background warm-up & foreground HomeActivity tracking
    // -------------------------------------------------------------------------
    private static void hookWarmUp(ClassLoader cl) {
        try {
            Class<?> homeCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.activities.HomeActivity", cl);
            if (homeCls == null) return;

            XposedHelpers.findAndHookMethod(
                    homeCls,
                    "onCreate",
                    Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Activity) {
                                activeHomeActivity = new WeakReference<>((Activity) param.thisObject);
                            }
                            if (param.thisObject instanceof Context) {
                                Context ctx = ((Context) param.thisObject).getApplicationContext();
                                appContext = ctx;
                                BridgeClient.reportActiveAsync(ctx, "pixel-search");
                                CjkMediaCache.warmUpAsync(ctx, true, true);
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    homeCls,
                    "onResume",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Activity) {
                                activeHomeActivity = new WeakReference<>((Activity) param.thisObject);
                            }
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "HomeActivity warm-up hook note: " + t.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // 11. App DB stale-row pruning: Apps2Task.call()
    // Pixel Search's Apps2Task only runs INSERT OR IGNORE and never removes
    // uninstalled apps, deleted work-profile rows, or old UIDs after reinstall.
    // -------------------------------------------------------------------------
    private static void hookAppDatabasePrune(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "rk.android.app.pixelsearch.helper.sync.Apps2Task",
                    cl,
                    "call",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!BridgeClient.getConfig(appContext).pixelSearchFixes) {
                                return;
                            }
                            try {
                                Object task = param.thisObject;
                                Object repo = XposedHelpers.getObjectField(task, "repository");
                                if (repo == null) return;
                                Object dao = XposedHelpers.getObjectField(repo, "dao");
                                if (dao == null) return;

                                final Set<String> liveKeys = new HashSet<>();
                                Object appsObj = XposedHelpers.getObjectField(task, "apps");
                                if (appsObj instanceof List) {
                                    for (Object item : (List<?>) appsObj) {
                                        if (item instanceof LauncherActivityInfo) {
                                            ApplicationInfo ai = ((LauncherActivityInfo) item).getApplicationInfo();
                                            if (ai != null && ai.packageName != null) {
                                                liveKeys.add(ai.packageName + ":" + ai.uid);
                                            }
                                        }
                                    }
                                }
                                Object resolvedObj = XposedHelpers.getObjectField(task, "allInstalledApps");
                                if (resolvedObj instanceof List) {
                                    for (Object item : (List<?>) resolvedObj) {
                                        if (item instanceof ResolveInfo) {
                                            ResolveInfo ri = (ResolveInfo) item;
                                            if (ri.activityInfo != null && ri.activityInfo.applicationInfo != null) {
                                                ApplicationInfo ai = ri.activityInfo.applicationInfo;
                                                if (ai.packageName != null) {
                                                    liveKeys.add(ai.packageName + ":" + ai.uid);
                                                }
                                            }
                                        }
                                    }
                                }

                                // Safety guard: never prune if Android returned an empty scan.
                                if (liveKeys.isEmpty()) {
                                    return;
                                }

                                final Object finalDao = dao;
                                Runnable pruneJob = new Runnable() {
                                    @Override
                                    public void run() {
                                        pruneStaleAppRows(finalDao, liveKeys);
                                    }
                                };

                                // Run on AppDatabase's single-thread FIFO write executor so this
                                // executes strictly AFTER Apps2Task's repository.insertAll(arrayList).
                                Executor dbExec = appDbWriteExecutor;
                                if (dbExec != null) {
                                    dbExec.execute(pruneJob);
                                } else {
                                    pruneJob.run();
                                }
                            } catch (Throwable t) {
                                Log.w(TAG, "Apps2Task prune schedule error: " + t.getMessage());
                            }
                        }
                    });
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook Apps2Task.call for stale-row pruning", t);
        }
    }

    private static void pruneStaleAppRows(Object dao, Set<String> liveKeys) {
        try {
            Object allObj = XposedHelpers.callMethod(dao, "getList");
            if (!(allObj instanceof List)) return;
            List<?> dbApps = (List<?>) allObj;
            if (dbApps.isEmpty()) return;

            Map<String, Object> liveByPkgUser = new HashMap<>(dbApps.size() * 2);
            for (Object app : dbApps) {
                if (app == null) continue;
                String pkg = (String) XposedHelpers.getObjectField(app, "packageName");
                int uid = XposedHelpers.getIntField(app, "uid");
                if (pkg != null && liveKeys.contains(pkg + ":" + uid)) {
                    liveByPkgUser.put(pkg + "#" + (uid / PER_USER_RANGE), app);
                }
            }

            int removed = 0;
            for (Object app : dbApps) {
                if (app == null) continue;
                String pkg = (String) XposedHelpers.getObjectField(app, "packageName");
                int uid = XposedHelpers.getIntField(app, "uid");
                if (pkg == null || liveKeys.contains(pkg + ":" + uid)) {
                    continue;
                }

                // Preserve pin/block/usage stats when an app was reinstalled with a new UID
                // inside the same user profile.
                Object liveReplacement = liveByPkgUser.get(pkg + "#" + (uid / PER_USER_RANGE));
                if (liveReplacement != null) {
                    int oldRank = XposedHelpers.getIntField(app, "rank");
                    int newRank = XposedHelpers.getIntField(liveReplacement, "rank");
                    long oldLast = XposedHelpers.getLongField(app, "last_launched");
                    long newLast = XposedHelpers.getLongField(liveReplacement, "last_launched");

                    int mergedRank = mergeReinstalledRank(oldRank, newRank);
                    long mergedLast = Math.max(oldLast, newLast);
                    if (mergedRank != newRank || mergedLast != newLast) {
                        XposedHelpers.setIntField(liveReplacement, "rank", mergedRank);
                        XposedHelpers.setLongField(liveReplacement, "last_launched", mergedLast);
                        XposedHelpers.callMethod(dao, "update", liveReplacement);
                    }
                }

                XposedHelpers.callMethod(dao, "remove", String.valueOf(uid), pkg);
                removed++;
            }

            if (removed > 0) {
                Log.i(TAG, "Pruned " + removed + " stale app rows from app_table");
                Handler mh = getMainHandler();
                if (mh != null) {
                    mh.post(new Runnable() {
                        @Override
                        public void run() {
                            refreshActiveHomeApps();
                        }
                    });
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "pruneStaleAppRows error: " + t.getMessage());
        }
    }

    private static int mergeReinstalledRank(int oldRank, int newRank) {
        if (newRank == RANK_BLOCKED || newRank == RANK_PINNED) {
            return newRank;
        }
        if (oldRank == RANK_BLOCKED || oldRank == RANK_PINNED) {
            return oldRank;
        }
        return Math.max(oldRank, newRank);
    }

    private static void refreshActiveHomeApps() {
        try {
            WeakReference<Activity> ref = activeHomeActivity;
            Activity home = ref != null ? ref.get() : null;
            if (home == null || home.isFinishing() || home.isDestroyed()) {
                return;
            }
            String query = "";
            try {
                Object binding = XposedHelpers.getObjectField(home, "binding");
                if (binding != null) {
                    Object searchBar = XposedHelpers.getObjectField(binding, "searchBar");
                    if (searchBar != null) {
                        Object qObj = XposedHelpers.callMethod(searchBar, "getQuery");
                        if (qObj instanceof String) {
                            query = (String) qObj;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            XposedHelpers.callMethod(home, "searchApps", query);
        } catch (Throwable t) {
            Log.w(TAG, "refreshActiveHomeApps note: " + t.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // 12. Safe app icon binding & exception fallback:
    //   - AppIconUtils.getIcon: return placeholder instead of throwing on missing pkg/user
    //     (which TaskRunner silently swallowed, leaving the previous app's icon stuck).
    //   - AppView.initApp: serve cached icons synchronously, clear icon immediately when
    //     rebound to a different app, and drop stale async callbacks by generation token.
    // -------------------------------------------------------------------------
    private static void hookAppIconLoading(ClassLoader cl) {
        try {
            Class<?> appIconUtilsCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.utils.AppIconUtils", cl);
            Class<?> prefCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.manager.PreferenceManager", cl);
            Class<?> appCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.database.app.App", cl);
            if (appIconUtilsCls != null && prefCls != null && appCls != null) {
                XposedHelpers.findAndHookMethod(
                        appIconUtilsCls,
                        "getIcon",
                        Context.class,
                        prefCls,
                        appCls,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (param.hasThrowable()) {
                                    Context ctx = (Context) param.args[0];
                                    Icon fallback = getPlaceholderIcon(ctx);
                                    if (fallback != null) {
                                        param.setResult(fallback);
                                    }
                                }
                            }
                        });
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook AppIconUtils.getIcon", t);
        }

        try {
            Class<?> appViewCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.views.AppView", cl);
            Class<?> appCls = XposedHelpers.findClassIfExists(
                    "rk.android.app.pixelsearch.database.app.App", cl);
            if (appViewCls != null && appCls != null) {
                XposedHelpers.findAndHookMethod(
                        appViewCls,
                        "initApp",
                        appCls,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (appIconUtilsGetIconMethod == null || !BridgeClient.getConfig(appContext).pixelSearchFixes) {
                                    return;
                                }
                                Object app = param.args[0];
                                if (app == null) {
                                    return;
                                }
                                try {
                                    Object appView = param.thisObject;
                                    Context ctx = (Context) XposedHelpers.getObjectField(appView, "context");
                                    Object prefMgr = XposedHelpers.getObjectField(appView, "preferenceManager");
                                    ImageView iconView = (ImageView) XposedHelpers.getObjectField(appView, "icon");
                                    TextView titleView = (TextView) XposedHelpers.getObjectField(appView, "title");
                                    if (ctx == null || prefMgr == null || iconView == null) {
                                        return;
                                    }

                                    boolean showName = true;
                                    if (prefIsAppNameVisibleMethod != null) {
                                        showName = Boolean.TRUE.equals(prefIsAppNameVisibleMethod.invoke(prefMgr));
                                    }
                                    if (showName && titleView != null) {
                                        String name = (String) XposedHelpers.getObjectField(app, "name");
                                        titleView.setText(name != null ? name : "");
                                    }

                                    if (iconView.getVisibility() == View.VISIBLE) {
                                        bindAppIcon(iconView, ctx, prefMgr, app);
                                    }
                                    param.setResult(null);
                                } catch (Throwable t) {
                                    Log.w(TAG, "AppView.initApp safe bind fallback: " + t.getMessage());
                                }
                            }
                        });
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook AppView.initApp", t);
        }
    }

    private static void bindAppIcon(final ImageView iconView, final Context ctx, final Object prefMgr, final Object app) {
        String pkg = (String) XposedHelpers.getObjectField(app, "packageName");
        int uid = XposedHelpers.getIntField(app, "uid");
        String iconPack = "icon.pack.default";
        try {
            if (prefGetIconPackMethod != null) {
                Object packObj = prefGetIconPackMethod.invoke(prefMgr);
                if (packObj instanceof String) {
                    iconPack = (String) packObj;
                }
            }
        } catch (Throwable ignored) {}

        final String cacheKey = (pkg != null ? pkg : "") + ":" + uid + ":" + iconPack;

        // Synchronous fast-path from AppIconUtils.sIconCache: zero flicker, zero async race.
        Icon cached = getCachedAppIcon(cacheKey);
        if (cached != null) {
            BOUND_ICONS.put(iconView, new BoundIconState(cacheKey, ICON_LOAD_SEQ.incrementAndGet()));
            applyIcon(iconView, cached, ctx);
            return;
        }

        // Clear any previous app's icon immediately before starting async load.
        BoundIconState prev = BOUND_ICONS.get(iconView);
        if (prev == null || !cacheKey.equals(prev.cacheKey)) {
            iconView.setImageDrawable(null);
        }

        final BoundIconState token = new BoundIconState(cacheKey, ICON_LOAD_SEQ.incrementAndGet());
        BOUND_ICONS.put(iconView, token);
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;

        getIconExecutor().execute(new Runnable() {
            @Override
            public void run() {
                Icon loaded = null;
                try {
                    Object res = appIconUtilsGetIconMethod.invoke(null, appCtx, prefMgr, app);
                    if (res instanceof Icon) {
                        loaded = (Icon) res;
                    }
                } catch (Throwable ignored) {}
                if (loaded == null) {
                    loaded = getPlaceholderIcon(appCtx);
                }
                final Icon finalIcon = loaded;
                Handler mh = getMainHandler();
                if (mh != null) {
                    mh.post(new Runnable() {
                        @Override
                        public void run() {
                            if (BOUND_ICONS.get(iconView) != token) {
                                return;
                            }
                            applyIcon(iconView, finalIcon, appCtx);
                        }
                    });
                }
            }
        });
    }

    private static Icon getCachedAppIcon(String cacheKey) {
        Object cache = appIconCacheObj;
        Method getMethod = appIconCacheGetMethod;
        if (cache == null || getMethod == null) {
            return null;
        }
        try {
            Object val = getMethod.invoke(cache, cacheKey);
            return val instanceof Icon ? (Icon) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void applyIcon(ImageView iconView, Icon icon, Context ctx) {
        if (icon != null) {
            try {
                iconView.setImageIcon(icon);
                return;
            } catch (Throwable ignored) {}
        }
        Icon fallback = getPlaceholderIcon(ctx);
        if (fallback != null) {
            try {
                iconView.setImageIcon(fallback);
                return;
            } catch (Throwable ignored) {}
        }
        try {
            iconView.setImageResource(android.R.drawable.sym_def_app_icon);
        } catch (Throwable ignored) {}
    }

    private static Icon getPlaceholderIcon(Context ctx) {
        Icon snap = cachedPlaceholderIcon;
        if (snap != null) {
            return snap;
        }
        if (ctx == null) {
            return null;
        }
        try {
            int resId = ctx.getResources().getIdentifier("_placeholder", "drawable", TARGET_PKG);
            if (resId > 0) {
                Icon icon = Icon.createWithResource(TARGET_PKG, resId);
                cachedPlaceholderIcon = icon;
                return icon;
            }
        } catch (Throwable ignored) {}
        try {
            Icon icon = Icon.createWithResource(ctx, android.R.drawable.sym_def_app_icon);
            cachedPlaceholderIcon = icon;
            return icon;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class BoundIconState {
        final String cacheKey;
        final long seq;

        BoundIconState(String cacheKey, long seq) {
            this.cacheKey = cacheKey;
            this.seq = seq;
        }
    }

    private static int minValidScore(int a, int b) {
        if (a == PinyinMatcher.NO_MATCH) return b;
        if (b == PinyinMatcher.NO_MATCH) return a;
        return Math.min(a, b);
    }

    /** Lightweight TTL + Room write-invalidated caches for Pixel Search Shortcuts & Settings. */
    private static final class PixelSearchRepoCache {
        private static final long SHORTCUTS_TTL_MS = 5_000L;
        private static final long SETTINGS_TTL_MS = 30_000L;

        private static final class ListSnapshot {
            final List<?> items;
            final long loadedAt;
            final int loadedGen;

            ListSnapshot(List<?> items, long loadedAt, int loadedGen) {
                this.items = items;
                this.loadedAt = loadedAt;
                this.loadedGen = loadedGen;
            }
        }

        private static final Object SHORTCUTS_LOCK = new Object();
        private static volatile ListSnapshot shortcutsSnap;
        private static final AtomicInteger shortcutsGen = new AtomicInteger(1);

        private static final Object SETTINGS_LOCK = new Object();
        private static volatile ListSnapshot settingsSnap;
        private static final AtomicInteger settingsGen = new AtomicInteger(1);

        static List<?> getShortcuts(Object shortcutRepository, ThreadLocal<Boolean> reentrantGuard) {
            long now = System.currentTimeMillis();
            ListSnapshot snap = shortcutsSnap;
            int curGen = shortcutsGen.get();
            if (snap != null && snap.loadedGen == curGen && (now - snap.loadedAt) < SHORTCUTS_TTL_MS) {
                return snap.items;
            }
            synchronized (SHORTCUTS_LOCK) {
                now = System.currentTimeMillis();
                int genBefore = shortcutsGen.get();
                snap = shortcutsSnap;
                if (snap != null && snap.loadedGen == genBefore && (now - snap.loadedAt) < SHORTCUTS_TTL_MS) {
                    return snap.items;
                }
                reentrantGuard.set(Boolean.TRUE);
                try {
                    Object all = XposedHelpers.callMethod(shortcutRepository, "getAppShortcuts", "");
                    if (all instanceof List) {
                        List<?> copy = Collections.unmodifiableList(new ArrayList<>((List<?>) all));
                        shortcutsSnap = new ListSnapshot(copy, System.currentTimeMillis(), genBefore);
                        return copy;
                    }
                } finally {
                    reentrantGuard.remove();
                }
                return Collections.emptyList();
            }
        }

        static void invalidateShortcuts() {
            shortcutsGen.incrementAndGet();
        }

        static List<?> getSettings(Object subSettingRepository) {
            long now = System.currentTimeMillis();
            ListSnapshot snap = settingsSnap;
            int curGen = settingsGen.get();
            if (snap != null && !snap.items.isEmpty() && snap.loadedGen == curGen && (now - snap.loadedAt) < SETTINGS_TTL_MS) {
                return snap.items;
            }
            synchronized (SETTINGS_LOCK) {
                now = System.currentTimeMillis();
                int genBefore = settingsGen.get();
                snap = settingsSnap;
                if (snap != null && !snap.items.isEmpty() && snap.loadedGen == genBefore && (now - snap.loadedAt) < SETTINGS_TTL_MS) {
                    return snap.items;
                }
                Object all = XposedHelpers.callMethod(subSettingRepository, "getAll");
                if (all instanceof List) {
                    List<?> copy = Collections.unmodifiableList(new ArrayList<>((List<?>) all));
                    if (!copy.isEmpty()) {
                        settingsSnap = new ListSnapshot(copy, System.currentTimeMillis(), genBefore);
                    }
                    return copy;
                }
                return Collections.emptyList();
            }
        }

        static void invalidateSettings() {
            settingsGen.incrementAndGet();
        }
    }
}
