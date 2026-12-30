package io.github.thd2020.pinyinsearch.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.thd2020.pinyinsearch.bridge.PinyinConfig
import io.github.thd2020.pinyinsearch.core.PinyinDict
import io.github.thd2020.pinyinsearch.ui.components.AppIconAvatar
import io.github.thd2020.pinyinsearch.ui.components.ExpressiveSegmentedItem
import io.github.thd2020.pinyinsearch.ui.components.ExpressiveSwitchRow
import io.github.thd2020.pinyinsearch.ui.components.ExpressiveTargetRow
import io.github.thd2020.pinyinsearch.ui.components.SectionHeading
import io.github.thd2020.pinyinsearch.ui.components.StatusHeroCard
import io.github.thd2020.pinyinsearch.ui.components.StatusPill
import io.github.thd2020.pinyinsearch.ui.model.AppRepository
import io.github.thd2020.pinyinsearch.ui.model.InstalledAppItem
import io.github.thd2020.pinyinsearch.ui.model.TargetAppStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val SAMPLE_QUERIES = listOf("zgyh", "zhihu", "wx", "dy", "hj", "cam")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PinyinSearchApp() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var refreshTick by remember { mutableIntStateOf(0) }

    var config by remember { mutableStateOf(AppRepository.loadConfig(context)) }
    var hideIcon by remember { mutableStateOf(AppRepository.isLauncherIconHidden(context)) }
    var targets by remember { mutableStateOf<List<TargetAppStatus>?>(null) }
    var allApps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var appsLoaded by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }

    // Refresh target active states whenever the user returns from LSPosed Manager or a launcher
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Load installed target statuses immediately (~15ms) without blocking on 100+ launcher icons
    LaunchedEffect(refreshTick) {
        val loadedTargets = withContext(Dispatchers.IO) {
            AppRepository.loadInstalledTargets(context)
        }
        targets = loadedTargets
    }

    // Warm up dictionary & load launchable apps for the Test tab in the background
    LaunchedEffect(Unit) {
        val loadedApps = withContext(Dispatchers.IO) {
            PinyinDict.warmUp()
            AppRepository.loadLaunchableApps(context)
        }
        allApps = loadedApps
        appsLoaded = true
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        topBar = {
            LargeTopAppBar(
                title = {
                    Text(
                        text = if (selectedTab == 0) "Pinyin Search" else "Test search",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    if (selectedTab == 0) {
                        IconButton(onClick = { refreshTick++ }) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh status",
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                    label = { Text("Overview") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    label = { Text("Test") },
                )
            }
        },
    ) { innerPadding ->
        AnimatedContent(
            targetState = selectedTab,
            label = "tabTransition",
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) { tab ->
            if (tab == 0) {
                OverviewTab(
                    targets = targets,
                    config = config,
                    hideIcon = hideIcon,
                    onConfigChange = { updated ->
                        config = updated
                        AppRepository.saveConfig(context, updated)
                    },
                    onHideIconChange = { hidden ->
                        hideIcon = hidden
                        AppRepository.setLauncherIconHidden(context, hidden)
                    },
                    onTargetClick = { pkg ->
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$pkg")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        try {
                            context.startActivity(intent)
                        } catch (_: Throwable) {}
                    },
                )
            } else {
                PlaygroundTab(
                    apps = allApps,
                    appsLoaded = appsLoaded,
                    query = query,
                    allowFuzzy = config.fuzzyMatching,
                    onQueryChange = { query = it },
                    onAppClick = { item -> AppRepository.launchApp(context, item) },
                )
            }
        }
    }
}

@Composable
private fun OverviewTab(
    targets: List<TargetAppStatus>?,
    config: PinyinConfig,
    hideIcon: Boolean,
    onConfigChange: (PinyinConfig) -> Unit,
    onHideIconChange: (Boolean) -> Unit,
    onTargetClick: (String) -> Unit,
) {
    if (targets == null) return
    val activeCount = targets.count { it.active }
    val hasLawnchair = targets.any {
        it.packageName == "app.lawnchair" || it.packageName.startsWith("app.lawnchair.")
    }
    val hasPixelSearch = targets.any { it.packageName == "rk.android.app.pixelsearch" }
    val optionCount = 2 + (if (hasLawnchair) 1 else 0) + (if (hasPixelSearch) 1 else 0)
    val lawnchairOptionIdx = 2
    val pixelSearchOptionIdx = if (hasLawnchair) 3 else 2

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "hero") {
            StatusHeroCard(
                activeCount = activeCount,
                installedCount = targets.size,
            )
        }

        if (targets.isNotEmpty()) {
            item(key = "targets_hdr") {
                SectionHeading("Installed launchers and search apps")
            }
            itemsIndexed(targets, key = { _, t -> t.packageName }) { idx, target ->
                val subtitle = buildString {
                    if (target.versionName.isNotEmpty()) {
                        append("v${target.versionName}")
                    }
                    if (!target.active) {
                        if (isNotEmpty()) append(" · ")
                        append("Tap to open app info")
                    }
                }
                ExpressiveTargetRow(
                    index = idx,
                    count = targets.size,
                    icon = target.icon,
                    title = target.label,
                    subtitle = subtitle,
                    active = target.active,
                    onClick = { onTargetClick(target.packageName) },
                )
            }
        }

        item(key = "options_hdr") {
            SectionHeading("Search options")
        }
        item(key = "opt_fuzzy") {
            ExpressiveSwitchRow(
                index = 0,
                count = optionCount,
                icon = Icons.Rounded.AutoFixHigh,
                title = "Fuzzy typo matching",
                subtitle = "Match close spelling mistakes in app names",
                checked = config.fuzzyMatching,
                onCheckedChange = {
                    onConfigChange(
                        PinyinConfig(
                            it,
                            config.mediaSearch,
                            config.pixelSearchFixes,
                            config.lawnchairSingleAppIcon,
                        ),
                    )
                },
            )
        }
        item(key = "opt_media") {
            ExpressiveSwitchRow(
                index = 1,
                count = optionCount,
                icon = Icons.Rounded.Contacts,
                title = "Contacts and files",
                subtitle = "Match Chinese contacts and filenames by Pinyin",
                checked = config.mediaSearch,
                onCheckedChange = {
                    onConfigChange(
                        PinyinConfig(
                            config.fuzzyMatching,
                            it,
                            config.pixelSearchFixes,
                            config.lawnchairSingleAppIcon,
                        ),
                    )
                },
            )
        }
        if (hasLawnchair) {
            item(key = "opt_lc_single_icon") {
                ExpressiveSwitchRow(
                    index = lawnchairOptionIdx,
                    count = optionCount,
                    icon = Icons.Rounded.Apps,
                    title = "Show single app as icon",
                    subtitle = "Keep the app icon for long-press actions when shortcuts appear",
                    checked = config.lawnchairSingleAppIcon,
                    onCheckedChange = {
                        onConfigChange(
                            PinyinConfig(
                                config.fuzzyMatching,
                                config.mediaSearch,
                                config.pixelSearchFixes,
                                it,
                            ),
                        )
                    },
                )
            }
        }
        if (hasPixelSearch) {
            item(key = "opt_ps_fixes") {
                ExpressiveSwitchRow(
                    index = pixelSearchOptionIdx,
                    count = optionCount,
                    icon = Icons.Rounded.CleaningServices,
                    title = "Fix Pixel Search duplicates and icons",
                    subtitle = "Remove uninstalled app entries and prevent mismatched icons",
                    checked = config.pixelSearchFixes,
                    onCheckedChange = {
                        onConfigChange(
                            PinyinConfig(
                                config.fuzzyMatching,
                                config.mediaSearch,
                                it,
                                config.lawnchairSingleAppIcon,
                            ),
                        )
                    },
                )
            }
        }

        item(key = "app_hdr") {
            SectionHeading("App")
        }
        item(key = "opt_hide_icon") {
            ExpressiveSwitchRow(
                index = 0,
                count = 1,
                icon = Icons.Rounded.VisibilityOff,
                title = "Hide app icon",
                subtitle = "Still reachable from LSPosed Manager",
                checked = hideIcon,
                onCheckedChange = onHideIconChange,
            )
        }

        item(key = "bottom_spacer") {
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PlaygroundTab(
    apps: List<InstalledAppItem>,
    appsLoaded: Boolean,
    query: String,
    allowFuzzy: Boolean,
    onQueryChange: (String) -> Unit,
    onAppClick: (InstalledAppItem) -> Unit,
) {
    val searchPair = remember(apps, query, allowFuzzy) {
        AppRepository.searchApps(apps, query, allowFuzzy)
    }
    val results = searchPair.first
    val elapsedMs = searchPair.second

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "search_field") {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                placeholder = { Text("Try zgyh, zhihu, or wx") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear")
                        }
                    }
                },
                shape = RoundedCornerShape(28.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        item(key = "chips") {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(SAMPLE_QUERIES) { sample ->
                    FilterChip(
                        selected = query.equals(sample, ignoreCase = true),
                        onClick = { onQueryChange(sample) },
                        label = { Text(sample) },
                        shape = RoundedCornerShape(50),
                    )
                }
            }
        }

        if (query.isBlank()) {
            item(key = "idle_note") {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                ) {
                    Text(
                        text = if (appsLoaded) {
                            "${apps.size} installed apps ready to search. Type Pinyin initials, full syllables, or mixed text above."
                        } else {
                            "Loading installed apps..."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            }
        } else {
            item(key = "result_stats") {
                val matchWord = if (results.size == 1) "match" else "matches"
                Text(
                    text = "${results.size} $matchWord across ${apps.size} apps (${String.format("%.2f", elapsedMs)} ms)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 8.dp),
                )
            }

            if (results.isEmpty()) {
                item(key = "no_matches") {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "No matching apps",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                }
            } else {
                itemsIndexed(
                    results,
                    key = { _, r -> "${r.app.componentName.flattenToShortString()}:${r.app.user.hashCode()}" },
                ) { idx, result ->
                    ExpressiveSegmentedItem(
                        index = idx,
                        count = results.size,
                        onClick = { onAppClick(result.app) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppIconAvatar(icon = result.app.icon, sizeDp = 40)
                            Spacer(Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = result.app.label,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = result.app.packageName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            StatusPill(
                                text = result.matchKind,
                                highlighted = result.score <= 5,
                            )
                        }
                    }
                }
            }
        }

        item(key = "play_spacer") {
            Spacer(Modifier.height(16.dp))
        }
    }
}
