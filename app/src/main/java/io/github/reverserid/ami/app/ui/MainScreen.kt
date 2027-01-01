package io.github.reverserid.ami.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import io.github.reverserid.ami.app.bridge.BridgeController
import io.github.reverserid.ami.app.service.XposedRepo
import io.github.reverserid.ami.app.ui.components.DxIcons
import io.github.reverserid.ami.proto.FrameworkInfo
import io.github.reverserid.ami.proto.TargetInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Badge
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarDefaults
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class MainTab(val label: String) {
    STATUS("Status"),
    TARGETS("Targets"),
    CONSOLE("Console"),
    SETTINGS("Settings"),
}

@Composable
fun MainScreen(
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
) {
    val service by XposedRepo.service.collectAsState()
    val bridgeState by BridgeController.state.collectAsState()
    val events by BridgeController.events.collectAsState()
    val engines by BridgeController.engines.collectAsState()

    var selectedTabName by rememberSaveable { mutableStateOf(MainTab.STATUS.name) }
    val currentTab = MainTab.entries.firstOrNull { it.name == selectedTabName } ?: MainTab.STATUS

    var frameworkInfo by remember { mutableStateOf<FrameworkInfo?>(null) }
    var scopeList by remember { mutableStateOf<List<String>>(emptyList()) }
    var runningTargets by remember { mutableStateOf<List<TargetInfo>>(emptyList()) }
    var targetsRefreshing by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    var lastSeenErrorCount by remember { mutableIntStateOf(0) }
    val totalErrorCount = events.count { it.type.equals("error", ignoreCase = true) }
    val unseenErrors = if (currentTab == MainTab.CONSOLE) 0 else (totalErrorCount - lastSeenErrorCount).coerceAtLeast(0)

    LaunchedEffect(currentTab, totalErrorCount) {
        if (totalErrorCount == 0) {
            lastSeenErrorCount = 0
        } else if (currentTab == MainTab.CONSOLE) {
            lastSeenErrorCount = totalErrorCount
        }
    }

    val scope = rememberCoroutineScope()

    val refreshFrameworkAndScope: () -> Unit = remember(service) {
        {
            val boundService = service
            if (boundService == null) {
                frameworkInfo = null
                scopeList = emptyList()
            } else {
                scope.launch {
                    val (fw, pkgs) = withContext(Dispatchers.IO) {
                        val info = runCatching { XposedRepo.frameworkInfo() }.getOrNull()
                        val currentScope = runCatching { XposedRepo.currentScope() }.getOrDefault(emptyList())
                        info to currentScope
                    }
                    frameworkInfo = fw
                    scopeList = pkgs
                }
            }
        }
    }

    val refreshTargetsAndEvents: () -> Unit = remember(service) {
        {
            nowMs = System.currentTimeMillis()
            BridgeController.refreshEvents()
            val boundService = service
            if (boundService == null) {
                runningTargets = emptyList()
                targetsRefreshing = false
            } else {
                targetsRefreshing = true
                scope.launch {
                    val targets = withContext(Dispatchers.IO) {
                        runCatching { XposedRepo.runningTargets() }.getOrDefault(emptyList())
                    }
                    runningTargets = targets
                    targetsRefreshing = false
                }
            }
        }
    }

    LaunchedEffect(service) {
        refreshFrameworkAndScope()
        refreshTargetsAndEvents()
    }

    LaunchedEffect(currentTab) {
        when (currentTab) {
            MainTab.STATUS -> refreshFrameworkAndScope()
            MainTab.TARGETS -> refreshTargetsAndEvents()
            MainTab.CONSOLE -> {
                nowMs = System.currentTimeMillis()
                BridgeController.refreshEvents()
            }
            MainTab.SETTINGS -> refreshFrameworkAndScope()
        }
    }

    LaunchedEffect(currentTab) {
        if (currentTab == MainTab.TARGETS || currentTab == MainTab.CONSOLE) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(4_000L)
            }
        }
    }

    val serviceSubtitle = when {
        service != null && bridgeState.running -> {
            val fwName = frameworkInfo?.name ?: "LSPosed"
            "$fwName bound · Bridge :${bridgeState.port} active"
        }
        service != null -> {
            val fwName = frameworkInfo?.name ?: "LSPosed"
            "$fwName bound · Bridge stopped"
        }
        bridgeState.running -> "Waiting for LSPosed service · Bridge :${bridgeState.port}"
        else -> "Waiting for LSPosed service"
    }

    val topAppBarScrollBehavior = MiuixScrollBehavior()

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MiuixTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = "Ami",
                largeTitle = "Ami",
                subtitle = serviceSubtitle,
                expandable = currentTab != MainTab.CONSOLE,
                scrollBehavior = if (currentTab != MainTab.CONSOLE) topAppBarScrollBehavior else null,
                actions = {
                    when (currentTab) {
                        MainTab.STATUS -> {
                            IconButton(onClick = refreshFrameworkAndScope) {
                                Icon(
                                    imageVector = DxIcons.Refresh,
                                    contentDescription = "Refresh status",
                                    modifier = Modifier.size(20.dp),
                                    tint = MiuixTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        MainTab.TARGETS -> {
                            IconButton(onClick = refreshTargetsAndEvents) {
                                Icon(
                                    imageVector = DxIcons.Refresh,
                                    contentDescription = "Refresh targets and engines",
                                    modifier = Modifier.size(20.dp),
                                    tint = MiuixTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        MainTab.CONSOLE -> {
                            IconButton(onClick = { BridgeController.refreshEvents() }) {
                                Icon(
                                    imageVector = DxIcons.Refresh,
                                    contentDescription = "Refresh events",
                                    modifier = Modifier.size(20.dp),
                                    tint = MiuixTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        MainTab.SETTINGS -> Unit
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar(
                color = MiuixTheme.colorScheme.surface,
                showDivider = true,
            ) {
                val itemColors = NavigationBarDefaults.navigationBarItemColors(
                    unselectedContentColor = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    selectedContentColor = MiuixTheme.colorScheme.primary,
                )
                val navItems = listOf(
                    Triple(MainTab.STATUS, DxIcons.Status, MainTab.STATUS.label),
                    Triple(MainTab.TARGETS, DxIcons.Targets, MainTab.TARGETS.label),
                    Triple(MainTab.CONSOLE, DxIcons.Console, MainTab.CONSOLE.label),
                    Triple(MainTab.SETTINGS, DxIcons.Settings, MainTab.SETTINGS.label),
                )
                navItems.forEach { (tab, icon, label) ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { selectedTabName = tab.name },
                        icon = icon,
                        label = label,
                        colors = itemColors,
                        badge = if (tab == MainTab.CONSOLE && unseenErrors > 0 && currentTab != MainTab.CONSOLE) {
                            {
                                Badge(containerColor = DxColors.StatusRed) {
                                    Text(
                                        text = if (unseenErrors > 9) "9+" else unseenErrors.toString(),
                                        color = MiuixTheme.colorScheme.onError,
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        },
        floatingActionButton = {
            if (currentTab == MainTab.TARGETS) {
                FloatingActionButton(
                    onClick = refreshTargetsAndEvents,
                    containerColor = MiuixTheme.colorScheme.primary,
                ) {
                    Icon(
                        imageVector = DxIcons.Refresh,
                        contentDescription = "Refresh targets and engines",
                        modifier = Modifier.size(24.dp),
                        tint = MiuixTheme.colorScheme.onPrimary,
                    )
                }
            }
        },
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        val contentPadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            bottom = innerPadding.calculateBottomPadding() + 16.dp,
            start = innerPadding.calculateStartPadding(layoutDirection),
            end = innerPadding.calculateEndPadding(layoutDirection),
        )

        Box(modifier = Modifier.fillMaxSize().imePadding()) {
            when (currentTab) {
                MainTab.STATUS -> StatusPage(
                    serviceBound = service != null,
                    serviceApiVersion = service?.apiVersion,
                    frameworkInfo = frameworkInfo,
                    scopeList = scopeList,
                    bridgeState = bridgeState,
                    scrollBehavior = topAppBarScrollBehavior,
                    contentPadding = contentPadding,
                    onToggleBridge = { enabled -> BridgeController.setBridgeEnabled(enabled) },
                    onRegenerateToken = { BridgeController.regenerateToken() },
                    onAddScope = { pkg, onResult ->
                        XposedRepo.addScope(listOf(pkg)) { ok, err ->
                            if (ok) {
                                refreshFrameworkAndScope()
                            }
                            onResult(ok, err)
                        }
                    },
                    onRemoveScope = { pkg ->
                        XposedRepo.removeScope(listOf(pkg))
                        refreshFrameworkAndScope()
                    },
                    onRefreshScope = refreshFrameworkAndScope,
                )
                MainTab.TARGETS -> TargetsPage(
                    serviceBound = service != null,
                    engines = engines,
                    runningTargets = runningTargets,
                    nowMs = nowMs,
                    refreshing = targetsRefreshing,
                    scrollBehavior = topAppBarScrollBehavior,
                    contentPadding = PaddingValues(
                        top = contentPadding.calculateTopPadding(),
                        bottom = contentPadding.calculateBottomPadding() + 68.dp,
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                    ),
                    onRefresh = refreshTargetsAndEvents,
                )
                MainTab.CONSOLE -> ConsolePage(
                    events = events,
                    nowMs = nowMs,
                    topPadding = innerPadding.calculateTopPadding(),
                    bottomPadding = innerPadding.calculateBottomPadding(),
                    onClearEvents = { BridgeController.clearEvents() },
                    onRefreshEvents = { BridgeController.refreshEvents() },
                )
                MainTab.SETTINGS -> SettingsPage(
                    themeMode = themeMode,
                    onThemeModeChange = onThemeModeChange,
                    serviceBound = service != null,
                    frameworkInfo = frameworkInfo,
                    bridgeState = bridgeState,
                    scrollBehavior = topAppBarScrollBehavior,
                    contentPadding = contentPadding,
                    onBridgeEnabledChange = { enabled -> BridgeController.setBridgeEnabled(enabled) },
                    onTokenEnabledChange = { enabled -> BridgeController.setTokenEnabled(enabled) },
                    onBindAllChange = { enabled -> BridgeController.setBindAll(enabled) },
                    onHotReloadAll = { onDone ->
                        XposedRepo.hotReload(null) { outcomes ->
                            onDone(outcomes)
                        }
                    },
                )
            }
        }
    }
}
