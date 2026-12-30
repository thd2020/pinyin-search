package io.github.thd2020.pinyinsearch.ui.model

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.os.UserManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.thd2020.pinyinsearch.bridge.PinyinBridgeProvider
import io.github.thd2020.pinyinsearch.bridge.PinyinConfig
import io.github.thd2020.pinyinsearch.core.PinyinMatcher

data class TargetAppStatus(
    val packageName: String,
    val label: String,
    val versionName: String,
    val icon: ImageBitmap?,
    val active: Boolean,
    val lastSeenMs: Long,
)

data class InstalledAppItem(
    val packageName: String,
    val componentName: ComponentName,
    val user: UserHandle,
    val label: String,
    val icon: ImageBitmap?,
)

data class ScoredAppResult(
    val app: InstalledAppItem,
    val score: Int,
    val matchKind: String,
)

object AppRepository {
    private val KNOWN_TARGETS = listOf(
        "com.google.android.apps.nexuslauncher",
        "app.lawnchair",
        "app.lawnchair.play",
        "app.lawnchair.nightly",
        "app.lawnchair.debug",
        "rk.android.app.pixelsearch",
        "com.android.launcher3",
        "org.lineageos.trebuchet",
    )

    private const val LAUNCHER_ALIAS_CLASS = "io.github.thd2020.pinyinsearch.LauncherAlias"

    fun loadConfig(context: Context): PinyinConfig {
        val prefs = context.getSharedPreferences(PinyinBridgeProvider.PREFS_CONFIG, Context.MODE_PRIVATE)
        return PinyinConfig.fromPrefs(prefs)
    }

    fun saveConfig(context: Context, config: PinyinConfig) {
        val prefs = context.getSharedPreferences(PinyinBridgeProvider.PREFS_CONFIG, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(PinyinConfig.KEY_FUZZY_MATCHING, config.fuzzyMatching)
            .putBoolean(PinyinConfig.KEY_MEDIA_SEARCH, config.mediaSearch)
            .putBoolean(PinyinConfig.KEY_PIXEL_SEARCH_FIXES, config.pixelSearchFixes)
            .putBoolean(PinyinConfig.KEY_LAWNCHAIR_SINGLE_APP_ICON, config.lawnchairSingleAppIcon)
            .apply()
    }

    fun isLauncherIconHidden(context: Context): Boolean {
        val cn = ComponentName(context.packageName, LAUNCHER_ALIAS_CLASS)
        return context.packageManager.getComponentEnabledSetting(cn) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }

    fun setLauncherIconHidden(context: Context, hidden: Boolean) {
        val cn = ComponentName(context.packageName, LAUNCHER_ALIAS_CLASS)
        val state = if (hidden) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        context.packageManager.setComponentEnabledSetting(cn, state, PackageManager.DONT_KILL_APP)
    }

    fun loadInstalledTargets(context: Context): List<TargetAppStatus> {
        val pm = context.packageManager
        val hb = context.getSharedPreferences(PinyinBridgeProvider.PREFS_HEARTBEATS, Context.MODE_PRIVATE)

        // Include known targets + any other Launcher3 fork that reported an active heartbeat
        val candidatePackages = LinkedHashSet<String>(KNOWN_TARGETS)
        for (key in hb.all.keys) {
            if (key.endsWith(":ts")) {
                candidatePackages.add(key.removeSuffix(":ts"))
            }
        }

        val out = mutableListOf<TargetAppStatus>()
        for (pkg in candidatePackages) {
            val pi = try {
                pm.getPackageInfo(pkg, 0)
            } catch (_: Throwable) {
                null
            } ?: continue
            val ai = pi.applicationInfo ?: continue
            val label = try {
                pm.getApplicationLabel(ai).toString()
            } catch (_: Throwable) {
                pkg
            }
            val icon = try {
                drawableToImageBitmap(pm.getApplicationIcon(ai), 96)
            } catch (_: Throwable) {
                null
            }
            val ts = hb.getLong("$pkg:ts", 0L)
            out.add(
                TargetAppStatus(
                    packageName = pkg,
                    label = label,
                    versionName = pi.versionName ?: "",
                    icon = icon,
                    active = ts > 0L,
                    lastSeenMs = ts,
                ),
            )
        }
        return out.sortedWith(compareByDescending<TargetAppStatus> { it.active }.thenBy { it.label.lowercase() })
    }

    fun loadLaunchableApps(context: Context): List<InstalledAppItem> {
        val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps ?: return emptyList()
        val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        val profiles = userManager?.userProfiles ?: listOf(android.os.Process.myUserHandle())
        val items = mutableListOf<InstalledAppItem>()
        for (profile in profiles) {
            val activities = try {
                launcherApps.getActivityList(null, profile)
            } catch (_: Throwable) {
                emptyList()
            }
            for (info in activities) {
                val label = info.label?.toString()?.trim().orEmpty()
                if (label.isEmpty()) continue
                val icon = try {
                    drawableToImageBitmap(info.getBadgedIcon(0), 96)
                } catch (_: Throwable) {
                    null
                }
                items.add(
                    InstalledAppItem(
                        packageName = info.applicationInfo.packageName,
                        componentName = info.componentName,
                        user = profile,
                        label = label,
                        icon = icon,
                    ),
                )
            }
        }
        return items.sortedBy { it.label.lowercase() }
    }

    fun searchApps(
        apps: List<InstalledAppItem>,
        query: String,
        allowFuzzy: Boolean,
    ): Pair<List<ScoredAppResult>, Double> {
        val parsed = PinyinMatcher.parseQuery(query)
        if (parsed.empty) return Pair(emptyList(), 0.0)

        val t0 = System.nanoTime()
        val hits = ArrayList<ScoredAppResult>()
        for (app in apps) {
            val s = PinyinMatcher.score(parsed, app.label, allowFuzzy)
            if (s != PinyinMatcher.NO_MATCH) {
                hits.add(ScoredAppResult(app, s, scoreLabel(s)))
            }
        }
        hits.sortWith(compareBy<ScoredAppResult> { it.score }.thenBy { it.app.label.lowercase() })
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        return Pair(hits.take(25), elapsedMs)
    }

    fun launchApp(context: Context, item: InstalledAppItem) {
        try {
            val la = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            if (la != null) {
                la.startMainActivity(item.componentName, item.user, null, null)
                return
            }
        } catch (_: Throwable) {}
        try {
            val intent = context.packageManager.getLaunchIntentForPackage(item.packageName)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
        } catch (_: Throwable) {}
    }

    private fun scoreLabel(score: Int): String = when {
        score == 0 -> "Exact"
        score == 1 -> "Prefix"
        score == 2 -> "Full Pinyin"
        score == 3 -> "Pinyin prefix"
        score in 4..5 -> "Initials"
        score in 6..9 -> "Pinyin"
        score in 10..19 -> "Contains"
        else -> "Fuzzy"
    }

    private fun drawableToImageBitmap(drawable: Drawable, sizePx: Int): ImageBitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val bmp = drawable.bitmap
            if (bmp.width <= sizePx * 2 && bmp.height <= sizePx * 2) {
                return bmp.asImageBitmap()
            }
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bitmap.asImageBitmap()
    }
}
