package io.github.thd2020.pinyinsearch.bridge;

import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Non-blocking IPC client used inside hooked target processes to report active status
 * and refresh user configuration from {@link PinyinBridgeProvider}.
 */
public final class BridgeClient {
    private static final long REFRESH_INTERVAL_MS = 10_000L;

    private static volatile PinyinConfig cached = PinyinConfig.DEFAULTS;
    private static volatile long lastFetchMs = 0L;
    private static final AtomicBoolean refreshing = new AtomicBoolean(false);
    private static final AtomicBoolean heartbeatSent = new AtomicBoolean(false);

    private BridgeClient() {}

    /** Returns the latest cached config without blocking; triggers an async refresh when stale. */
    public static PinyinConfig getConfig(final Context ctx) {
        long now = System.currentTimeMillis();
        if (ctx != null && (now - lastFetchMs) >= REFRESH_INTERVAL_MS
                && refreshing.compareAndSet(false, true)) {
            final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        ContentResolver cr = appCtx.getContentResolver();
                        if (cr != null) {
                            Bundle b = cr.call(
                                    PinyinBridgeProvider.CONTENT_URI,
                                    PinyinBridgeProvider.METHOD_GET_CONFIG,
                                    null,
                                    null);
                            if (b != null) {
                                cached = PinyinConfig.fromBundle(b);
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        lastFetchMs = System.currentTimeMillis();
                        refreshing.set(false);
                    }
                }
            }, "pinyin-search-cfg");
            t.setDaemon(true);
            t.start();
        }
        return cached;
    }

    /** Reports once per target process that an adapter is active and primes config cache. */
    public static void reportActiveAsync(final Context ctx, final String adapterId) {
        if (ctx == null || !heartbeatSent.compareAndSet(false, true)) {
            return;
        }
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String ver = "";
                    try {
                        PackageInfo pi = appCtx.getPackageManager().getPackageInfo(appCtx.getPackageName(), 0);
                        if (pi != null && pi.versionName != null) {
                            ver = pi.versionName;
                        }
                    } catch (Throwable ignored) {}
                    Bundle extras = new Bundle();
                    extras.putString(PinyinBridgeProvider.EXTRA_ADAPTER_ID, adapterId);
                    extras.putString(PinyinBridgeProvider.EXTRA_VERSION_NAME, ver);
                    ContentResolver cr = appCtx.getContentResolver();
                    if (cr != null) {
                        Bundle cfg = cr.call(
                                PinyinBridgeProvider.CONTENT_URI,
                                PinyinBridgeProvider.METHOD_REPORT_ACTIVE,
                                null,
                                extras);
                        if (cfg != null) {
                            cached = PinyinConfig.fromBundle(cfg);
                            lastFetchMs = System.currentTimeMillis();
                        }
                    }
                } catch (Throwable ignored) {
                    // Module app may be force-stopped or restricted; fall back silently to defaults.
                }
            }
        }, "pinyin-search-hb");
        t.setDaemon(true);
        t.start();
    }
}
