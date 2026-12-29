package io.github.thd2020.pinyinsearch;

import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Target-specific adapter wired into the shared Mandarin Pinyin engine.
 *
 * <p>Adapters are checked in registry order; the first matching adapter owns hooking
 * for that process. Keep each adapter isolated so failure in one target never affects others.
 */
public interface SearchAdapter {
    /** Short stable identifier used in logcat diagnostics (e.g. "pixel-launcher"). */
    String id();

    /** Returns true if this adapter handles the loaded package/classloader. */
    boolean matches(XC_LoadPackage.LoadPackageParam lpparam);

    /** Installs hooks backed by {@link io.github.thd2020.pinyinsearch.core.PinyinMatcher}. */
    void install(XC_LoadPackage.LoadPackageParam lpparam);
}
