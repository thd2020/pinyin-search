package io.github.thd2020.pinyinsearch.bridge;

import android.content.SharedPreferences;
import android.os.Bundle;

/** Immutable user configuration snapshot shared between the Material 3 UI and hooked launchers. */
public final class PinyinConfig {
    public static final String KEY_FUZZY_MATCHING = "fuzzy_matching";
    public static final String KEY_MEDIA_SEARCH = "media_search";
    public static final String KEY_PIXEL_SEARCH_FIXES = "pixel_search_fixes";
    public static final String KEY_LAWNCHAIR_SINGLE_APP_ICON = "lawnchair_single_app_icon";

    public static final PinyinConfig DEFAULTS = new PinyinConfig(true, true, true, true);

    public final boolean fuzzyMatching;
    public final boolean mediaSearch;
    public final boolean pixelSearchFixes;
    public final boolean lawnchairSingleAppIcon;

    public PinyinConfig(
            boolean fuzzyMatching,
            boolean mediaSearch,
            boolean pixelSearchFixes,
            boolean lawnchairSingleAppIcon
    ) {
        this.fuzzyMatching = fuzzyMatching;
        this.mediaSearch = mediaSearch;
        this.pixelSearchFixes = pixelSearchFixes;
        this.lawnchairSingleAppIcon = lawnchairSingleAppIcon;
    }

    public static PinyinConfig fromPrefs(SharedPreferences prefs) {
        if (prefs == null) return DEFAULTS;
        return new PinyinConfig(
                prefs.getBoolean(KEY_FUZZY_MATCHING, true),
                prefs.getBoolean(KEY_MEDIA_SEARCH, true),
                prefs.getBoolean(KEY_PIXEL_SEARCH_FIXES, true),
                prefs.getBoolean(KEY_LAWNCHAIR_SINGLE_APP_ICON, true)
        );
    }

    public static PinyinConfig fromBundle(Bundle b) {
        if (b == null) return DEFAULTS;
        return new PinyinConfig(
                b.getBoolean(KEY_FUZZY_MATCHING, true),
                b.getBoolean(KEY_MEDIA_SEARCH, true),
                b.getBoolean(KEY_PIXEL_SEARCH_FIXES, true),
                b.getBoolean(KEY_LAWNCHAIR_SINGLE_APP_ICON, true)
        );
    }

    public Bundle toBundle() {
        Bundle b = new Bundle();
        b.putBoolean(KEY_FUZZY_MATCHING, fuzzyMatching);
        b.putBoolean(KEY_MEDIA_SEARCH, mediaSearch);
        b.putBoolean(KEY_PIXEL_SEARCH_FIXES, pixelSearchFixes);
        b.putBoolean(KEY_LAWNCHAIR_SINGLE_APP_ICON, lawnchairSingleAppIcon);
        return b;
    }
}
