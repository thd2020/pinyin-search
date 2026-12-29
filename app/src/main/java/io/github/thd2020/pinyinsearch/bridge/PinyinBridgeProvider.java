package io.github.thd2020.pinyinsearch.bridge;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Lightweight Binder bridge allowing hooked launchers to read live settings and report
 * active adapter heartbeats without deprecated XSharedPreferences or cross-app file access.
 */
public final class PinyinBridgeProvider extends ContentProvider {
    public static final String AUTHORITY = "io.github.thd2020.pinyinsearch.bridge";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY);

    public static final String PREFS_CONFIG = "pinyin_search_config";
    public static final String PREFS_HEARTBEATS = "pinyin_search_heartbeats";

    public static final String METHOD_GET_CONFIG = "get_config";
    public static final String METHOD_REPORT_ACTIVE = "report_active";
    public static final String EXTRA_ADAPTER_ID = "adapter_id";
    public static final String EXTRA_VERSION_NAME = "version_name";

    private static final Set<String> VALID_ADAPTER_IDS = new HashSet<>(Arrays.asList(
            "pixel-launcher", "lawnchair", "pixel-search", "launcher3"));

    private static final Set<String> KNOWN_PACKAGES = new HashSet<>(Arrays.asList(
            "com.google.android.apps.nexuslauncher",
            "app.lawnchair",
            "app.lawnchair.play",
            "app.lawnchair.nightly",
            "app.lawnchair.debug",
            "rk.android.app.pixelsearch",
            "com.android.launcher3",
            "org.lineageos.trebuchet"));

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context ctx = getContext();
        if (ctx == null) return null;

        if (METHOD_GET_CONFIG.equals(method)) {
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS_CONFIG, Context.MODE_PRIVATE);
            return PinyinConfig.fromPrefs(prefs).toBundle();
        }

        if (METHOD_REPORT_ACTIVE.equals(method)) {
            String caller = getCallingPackage();
            if (caller == null || caller.isEmpty() || !isAuthorizedReporter(ctx, caller)) {
                return null;
            }
            String adapterId = extras != null ? extras.getString(EXTRA_ADAPTER_ID, "") : "";
            if (!VALID_ADAPTER_IDS.contains(adapterId)) {
                return null;
            }
            String ver = extras != null ? extras.getString(EXTRA_VERSION_NAME, "") : "";
            if (ver != null && ver.length() > 64) {
                ver = ver.substring(0, 64);
            }
            SharedPreferences hb = ctx.getSharedPreferences(PREFS_HEARTBEATS, Context.MODE_PRIVATE);
            hb.edit()
                    .putLong(caller + ":ts", System.currentTimeMillis())
                    .putString(caller + ":adapter", adapterId)
                    .putString(caller + ":ver", ver != null ? ver : "")
                    .apply();
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS_CONFIG, Context.MODE_PRIVATE);
            return PinyinConfig.fromPrefs(prefs).toBundle();
        }
        return null;
    }

    private static boolean isAuthorizedReporter(Context ctx, String caller) {
        if (KNOWN_PACKAGES.contains(caller)) {
            return true;
        }
        // Allow user-scoped third-party Launcher3 forks that register as a HOME launcher
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.setPackage(caller);
            List<ResolveInfo> matches = pm.queryIntentActivities(home, 0);
            return matches != null && !matches.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
