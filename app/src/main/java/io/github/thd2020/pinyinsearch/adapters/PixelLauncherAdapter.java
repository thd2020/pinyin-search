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

/**
 * Adapter for Google Pixel Launcher ({@code com.google.android.apps.nexuslauncher}).
 *
 * <p>Hooks two unobfuscated surfaces (zero DexKit, resilient to monthly R8 updates):
 * <ol>
 *   <li>{@code AllAppsStore.setApps} + {@code android.app.search.SearchSession.query} to inject
 *       Pinyin-matched application {@code SearchTarget}s into AiAi Device Search results.</li>
 *   <li>{@code StringMatcherUtility.matches} for local fallback app search and widget search.</li>
 * </ol>
 */
public final class PixelLauncherAdapter implements SearchAdapter {
    private static final String TAG = PinyinSearchModule.TAG;
    private static final String TARGET_PKG = "com.google.android.apps.nexuslauncher";

    @Override
    public String id() {
        return "pixel-launcher";
    }

    @Override
    public boolean matches(XC_LoadPackage.LoadPackageParam lpparam) {
        return TARGET_PKG.equals(lpparam.packageName);
    }

    @Override
    public void install(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader cl = lpparam.classLoader;
        Launcher3Hooks.hookAllAppsStore(cl);
        Launcher3Hooks.hookSearchSessionQuery(cl);
        Launcher3Hooks.hookStringMatcherUtility(cl);
        hookWarmUp(cl);
    }

    private static void hookWarmUp(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Context) {
                                Context ctx = ((Context) param.thisObject).getApplicationContext();
                                BridgeClient.reportActiveAsync(ctx, "pixel-launcher");
                                CjkMediaCache.warmUpAsync(ctx, false, false);
                            }
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "PixelLauncher warm-up note: " + t.getMessage());
        }
    }
}
