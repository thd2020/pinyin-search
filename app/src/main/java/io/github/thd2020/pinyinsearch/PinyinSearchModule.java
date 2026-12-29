package io.github.thd2020.pinyinsearch;

import android.util.Log;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import io.github.thd2020.pinyinsearch.adapters.Launcher3Adapter;
import io.github.thd2020.pinyinsearch.adapters.LawnchairAdapter;
import io.github.thd2020.pinyinsearch.adapters.PixelLauncherAdapter;
import io.github.thd2020.pinyinsearch.adapters.PixelSearchAdapter;
import java.util.Arrays;
import java.util.List;

/**
 * Unified LSPosed entrypoint dispatching target apps to thin adapters backed by the
 * shared Mandarin Pinyin search engine ({@code io.github.thd2020.pinyinsearch.core}).
 */
public final class PinyinSearchModule implements IXposedHookLoadPackage {
    public static final String TAG = "PinyinSearch";

    private static final List<SearchAdapter> ADAPTERS = Arrays.<SearchAdapter>asList(
            new PixelSearchAdapter(),
            new LawnchairAdapter(),
            new PixelLauncherAdapter(),
            new Launcher3Adapter()
    );

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null || lpparam.classLoader == null) {
            return;
        }
        // Only hook the app's main process (skip :wallpaper, :service, :quickstep helpers).
        if (lpparam.processName != null && !lpparam.packageName.equals(lpparam.processName)) {
            return;
        }
        // Never hook ourselves if accidentally scoped.
        if ("io.github.thd2020.pinyinsearch".equals(lpparam.packageName)) {
            return;
        }

        for (SearchAdapter adapter : ADAPTERS) {
            boolean matched = false;
            try {
                matched = adapter.matches(lpparam);
            } catch (Throwable t) {
                Log.w(TAG, "Adapter match check failed [" + adapter.id() + "]: " + t.getMessage());
            }
            if (!matched) {
                continue;
            }
            try {
                adapter.install(lpparam);
                Log.i(TAG, "Installed adapter [" + adapter.id() + "] for " + lpparam.packageName);
            } catch (Throwable t) {
                Log.e(TAG, "Adapter install failed [" + adapter.id() + "] for " + lpparam.packageName, t);
            }
            return;
        }
    }
}
