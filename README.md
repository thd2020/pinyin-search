# Pinyin Search

[![License: MIT](https://img.shields.io/github/license/thd2020/pinyin-search)](LICENSE)

An LSPosed module built as a **shared Mandarin Pinyin search engine** (`:core`) paired with **thin, update-resilient per-app adapters** (`:app`) and a **Material 3 Expressive** companion UI for Android launchers and search aggregators.

## Supported targets

| Target | Package(s) | What gets Pinyin search | How it hooks (zero DexKit) |
|---|---|---|---|
| **Pixel Launcher** | `com.google.android.apps.nexuslauncher` | App drawer search (primary AiAi Device Search + local fallback) and widget search | Unobfuscated `SearchSession.query` `SearchTarget` injection + `AllAppsStore` + `StringMatcherUtility.matches` |
| **Lawnchair** (15 & 16) | `app.lawnchair`, `.play`, `.nightly`, `.debug` | LocalSearch & AppSearch apps (normal & fuzzy, respecting hidden apps), single-app shortcuts (keeping the app itself as an icon for long-press actions), contacts, files, widgets | Runtime discovery of `AppSearchProvider` & `LawnchairSearchAlgorithm` via `AllAppsSearchBarController.initialize` + `StringMatcherUtility.matches` + `ContentResolver.query` SQL enrichment |
| **Pixel Search** | `rk.android.app.pixelsearch` | Apps (fuzzy ON/OFF & Manage Apps), contacts, shortcuts, files, calendar, 51 Android Settings aliases, search history; also fixes stale duplicate app rows & recycled icon leaks | Direct hooks on Pixel Search's search utilities, repositories, `Apps2Task`, and `AppView` |
| **AOSP Launcher3 forks** | `com.android.launcher3`, `org.lineageos.trebuchet`, crDroid Home, PixelOS, etc. | App drawer search (with Pinyin-score ranking) and widget search | Unobfuscated `StringMatcherUtility.matches` + `DefaultAppSearchAlgorithm.getTitleMatchResult` |

You can also scope any other Launcher3-based launcher manually in LSPosed Manager — `Launcher3Adapter` activates automatically whenever `com.android.launcher3.search.StringMatcherUtility` is present.

## Features

- **Full Pinyin, initials, digraphs, and mixed queries**:
  - Full pinyin (`weixin` -> 微信, `zhifubao` -> 支付宝, `wangyiyunyinyue` -> 网易云音乐)
  - Initials / 首字母 (`wx`, `zfb`, `wyyyy`, `zgyh`) and digraph initials (`zhshyh`, `chq`, `shzh`)
  - Partial / mixed prefixes (`weix`, `wxin`, `zhaosh`, `zsyinhang`) and spaced queries (`wei xin`)
  - Mixed Chinese + Pinyin (`微信jt` -> 微信截图, `张s` -> 张三) and Latin + Pinyin (`qqyy` -> QQ音乐, `2026ht` -> 2026合同.pdf)
  - Modern Mandarin polyphones (`招商银行` `hang`, `网易云音乐` `yue`, `重庆` `chong`, `长沙` `chang`, surnames `单`/`曾`/`沈`/`查`/`解`/`区`)
  - Dual `v` / `u` input for `ü` (`lv`/`lu` -> 绿/旅, `nv`/`nu` -> 女)
- **Material 3 Expressive companion UI** (`MaterialExpressiveTheme`, `MotionScheme.expressive()`, and Android 12+ Material You dynamic colors):
  - Live per-launcher active status via a lightweight Binder bridge (`PinyinBridgeProvider`)
  - Live search toggles (fuzzy matching, contacts & files, Lawnchair single-app icon layout, Pixel Search duplicate/icon fixes, hide launcher icon)
  - Built-in interactive Pinyin search playground across your real installed apps
- **Zero-dependency core**: pure JVM `:core` library with embedded 20,924-char BMP CJK + polyphone dictionary (`mozillazg/pinyin-data`), zero native `.so` bloat, zero runtime disk I/O.

## Architecture

```
pinyin-search/
├── core/                                    # Pure JVM library (zero Android / Xposed deps)
│   ├── PinyinDict.java                      # O(1) BMP CJK + polyphone table
│   ├── PinyinMatcher.java                   # Syllable-aligned matcher & unified scorer
│   └── SettingsAliases.java                 # Chinese aliases for 51 Android Settings actions
├── xposed-stubs/                            # Compile-only Xposed API 82 & android.app.search stubs
└── app/                                     # LSPosed module + Material 3 Expressive UI
    ├── PinyinSearchModule.java              # Main-process guard + ordered adapter dispatch
    ├── SearchAdapter.java                   # Minimal adapter contract (id, matches, install)
    ├── bridge/                              # Live config & per-target heartbeat ContentProvider
    ├── adapters/
    │   ├── CjkMediaCache.java               # Shared ContentObserver-backed Contacts & MediaStore cache
    │   ├── Launcher3Hooks.java              # Shared StringMatcherUtility & AllAppsStore hooks
    │   ├── SearchSessionHook.java           # Isolated API 31+ SearchSession SearchTarget injection
    │   ├── PixelSearchAdapter.java          # rk.android.app.pixelsearch
    │   ├── LawnchairAdapter.java            # app.lawnchair*
    │   ├── PixelLauncherAdapter.java        # com.google.android.apps.nexuslauncher
    │   └── Launcher3Adapter.java            # Generic AOSP Launcher3 / Trebuchet / crDroid fallback
    └── ui/                                  # Jetpack Compose Material 3 Expressive settings & playground
```

### Adding a new adapter

1. Create a class in `app/.../adapters/` implementing `SearchAdapter` (`id()`, `matches(lpparam)`, `install(lpparam)`).
2. Score labels with `PinyinMatcher.score(query, label, allowFuzzy)`.
3. Register the adapter in `PinyinSearchModule.ADAPTERS` and add its package name to `app/src/main/res/values/arrays.xml`.

## Setup

1. Install the latest APK from [Releases](https://github.com/thd2020/pinyin-search/releases) (or via the LSPosed Modules Repository).
2. Open **LSPosed Manager -> Modules -> Pinyin Search**, enable the module, and keep the launchers/search apps you use checked.
3. Force-stop and reopen your target launcher(s), then open **Pinyin Search** to verify live active status and customize options.

## Building from source

Requires JDK 17+ (21 recommended) and Android SDK (`platforms/android-36`):

```bash
./gradlew :core:check :app:assembleRelease
```

The release APK is written to `app/build/outputs/apk/release/`.

## License

[MIT](LICENSE)
