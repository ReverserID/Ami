package io.github.reverserid.ami.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.reverserid.ami.R
import io.github.reverserid.ami.app.ui.DxColors
import io.github.reverserid.ami.app.ui.components.CardDetailRow
import io.github.reverserid.ami.app.ui.components.CodeBox
import io.github.reverserid.ami.app.ui.components.DxIcons
import io.github.reverserid.ami.app.ui.components.InlineBanner
import io.github.reverserid.ami.app.ui.components.InfoChip
import io.github.reverserid.ami.app.ui.components.SectionCard
import io.github.reverserid.ami.app.ui.components.SelectableChip
import io.github.reverserid.ami.app.ui.components.StatusDot
import io.github.reverserid.ami.proto.BridgeState
import io.github.reverserid.ami.proto.DxProto
import io.github.reverserid.ami.proto.FrameworkInfo
import io.github.reverserid.ami.proto.HotReloadOutcome
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun SettingsPage(
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    serviceBound: Boolean,
    frameworkInfo: FrameworkInfo?,
    bridgeState: BridgeState,
    scrollBehavior: ScrollBehavior,
    contentPadding: PaddingValues,
    onBridgeEnabledChange: (Boolean) -> Unit,
    onTokenEnabledChange: (Boolean) -> Unit,
    onBindAllChange: (Boolean) -> Unit,
    onHotReloadAll: ((List<HotReloadOutcome>) -> Unit) -> Unit,
) {
    var hotReloading by remember { mutableStateOf(false) }
    var hotReloadResults by remember { mutableStateOf<List<HotReloadOutcome>?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        contentPadding = contentPadding,
    ) {
        item(key = "appearance") {
            SectionCard(
                title = "Appearance",
                insideMargin = PaddingValues(16.dp),
            ) {
                Text(
                    text = "Theme Mode",
                    style = MiuixTheme.textStyles.headline1,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Persisted in local preferences (${themeMode.prefValue})",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ThemeMode.entries.forEach { mode ->
                        SelectableChip(
                            text = mode.label,
                            selected = themeMode == mode,
                            onClick = { onThemeModeChange(mode) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        item(key = "bridge_settings") {
            SectionCard(
                title = "Bridge",
                insideMargin = PaddingValues(0.dp),
            ) {
                SwitchPreference(
                    checked = bridgeState.running,
                    onCheckedChange = onBridgeEnabledChange,
                    title = "Bridge Enabled",
                    summary = if (bridgeState.running) {
                        "HTTP server listening on 127.0.0.1:${bridgeState.port}"
                    } else {
                        "HTTP bridge server is stopped"
                    },
                )

                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

                SwitchPreference(
                    checked = bridgeState.tokenEnabled,
                    onCheckedChange = onTokenEnabledChange,
                    title = "Token Authentication",
                    summary = "Require X-DX-Token header on /status, /cmd, /hook, /eval",
                )

                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

                SwitchPreference(
                    checked = bridgeState.bindAll,
                    onCheckedChange = onBindAllChange,
                    title = "Listen On All Interfaces",
                    summary = if (bridgeState.bindAll) {
                        "Serving on ${bridgeState.hostAddress ?: "0.0.0.0"}:${bridgeState.port} — any host on this network can connect" + if (!bridgeState.tokenEnabled) " (token auth OFF: insecure)" else ""
                    } else {
                        "Loopback only (127.0.0.1, use adb forward). Enable for direct Wi-Fi/LAN access from the host."
                    },
                )

                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))

                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    CardDetailRow(
                        label = "Listening Port",
                        trailing = {
                            InfoChip(
                                text = "${bridgeState.port}",
                                monospace = true,
                                compact = true,
                                containerColor = MiuixTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MiuixTheme.colorScheme.onSurface,
                            )
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (bridgeState.bindAll) "Fixed at ${DxProto.DEFAULT_PORT} in v1. Connect from host directly: http://${bridgeState.hostAddress ?: "<device-ip>"}:${bridgeState.port}." else "Fixed at ${DxProto.DEFAULT_PORT} in v1. Forward from host with adb forward tcp:${bridgeState.port} tcp:${bridgeState.port}.",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        item(key = "module_ops") {
            SectionCard(
                title = "Module",
                insideMargin = PaddingValues(16.dp),
            ) {
                Text(
                    text = "Hot Reload",
                    style = MiuixTheme.textStyles.headline1,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Swap loaded module code across running hooked processes via libxposed API 102 hotReloadModule.",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(12.dp))

                Button(
                    onClick = {
                        hotReloading = true
                        hotReloadResults = null
                        onHotReloadAll { outcomes ->
                            hotReloading = false
                            hotReloadResults = outcomes
                        }
                    },
                    enabled = serviceBound && !hotReloading,
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 14.dp,
                    minHeight = 44.dp,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    if (hotReloading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            size = 18.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Reloading targets…",
                            style = MiuixTheme.textStyles.button,
                            color = MiuixTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            imageVector = DxIcons.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MiuixTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Hot reload all targets",
                            style = MiuixTheme.textStyles.button,
                            color = MiuixTheme.colorScheme.onPrimary,
                        )
                    }
                }

                if (!serviceBound) {
                    Spacer(Modifier.height(10.dp))
                    InlineBanner(
                        text = "LSPosed service is not bound.",
                        isError = true,
                    )
                }

                val outcomes = hotReloadResults
                if (outcomes != null) {
                    Spacer(Modifier.height(12.dp))
                    if (outcomes.isEmpty()) {
                        InlineBanner(
                            text = "No running hooked targets found to reload.",
                            isError = false,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            outcomes.forEach { outcome ->
                                HotReloadOutcomeRow(outcome = outcome)
                            }
                        }
                    }
                }
            }
        }

        item(key = "about") {
            SectionCard(
                title = "About",
                insideMargin = PaddingValues(16.dp),
            ) {
                val context = LocalContext.current
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_logo_foreground),
                        contentDescription = "Ami logo",
                        modifier = Modifier.size(44.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Ami",
                            style = MiuixTheme.textStyles.title3,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Dynamic hook engine",
                            style = MiuixTheme.textStyles.footnote2,
                            color = DxColors.BrandRose,
                        )
                    }
                    InfoChip(
                        text = "v${DxProto.VERSION}",
                        containerColor = MiuixTheme.colorScheme.tertiaryContainer,
                        contentColor = MiuixTheme.colorScheme.onTertiaryContainer,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleBackground(
                            color = DxColors.SoftRoseContainer,
                            cornerRadius = 12.dp,
                        )
                        .clickable {
                            try {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://reverser.id")),
                                )
                            } catch (_: Throwable) {
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "reverser.id",
                            style = MiuixTheme.textStyles.main,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFFB04A52),
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Indonesian Reverse Engineering Community — tap to visit",
                            style = MiuixTheme.textStyles.footnote2,
                            color = Color(0xFF8A7E84),
                        )
                    }
                    Icon(
                        imageVector = DxIcons.ChevronDown,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = Color(0xFFB04A52),
                    )
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                CardDetailRow(
                    label = "Module API",
                    value = "libxposed API 102",
                    monospaceValue = true,
                )
                Spacer(Modifier.height(10.dp))
                CardDetailRow(
                    label = "Framework",
                    value = frameworkInfo?.let { "${it.name} ${it.version}" } ?: "LSPosed required (>= 2.1.0)",
                )
                Spacer(Modifier.height(10.dp))
                CardDetailRow(
                    label = "Transport",
                    value = "Remote Prefs + Files",
                )
                Spacer(Modifier.height(10.dp))
                CardDetailRow(
                    label = "Target SDK",
                    value = "Android API 37",
                )

                Spacer(Modifier.height(14.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleBackground(
                            color = MiuixTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f),
                            cornerRadius = 12.dp,
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(active = true, size = 7.dp)
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "MCP ready",
                            style = MiuixTheme.textStyles.footnote1,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Connect host MCP client over 127.0.0.1:${bridgeState.port} using X-DX-Token.",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                CodeBox(
                    text = "adb forward tcp:${bridgeState.port} tcp:${bridgeState.port}",
                    fontSizeSp = 11.5f,
                )
            }
        }
    }
}

@Composable
private fun HotReloadOutcomeRow(outcome: HotReloadOutcome) {
    val succeeded = outcome.status.equals("SUCCEEDED", ignoreCase = true)
    val failed = outcome.status.equals("FAILED", ignoreCase = true) ||
        outcome.status.equals("PROCESS_DIED", ignoreCase = true)
    val dotColor = when {
        succeeded -> DxColors.StatusGreen
        failed -> DxColors.StatusRed
        else -> DxColors.WarningAmber
    }
    val chipBg = when {
        succeeded -> DxColors.StatusGreen.copy(alpha = 0.15f)
        failed -> DxColors.StatusRed.copy(alpha = 0.15f)
        else -> DxColors.WarningAmber.copy(alpha = 0.16f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .squircleBackground(
                color = MiuixTheme.colorScheme.surfaceContainerHigh,
                cornerRadius = 12.dp,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(
                    active = true,
                    activeColor = dotColor,
                    inactiveColor = dotColor,
                    size = 8.dp,
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = outcome.processName,
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "PID ${outcome.pid}",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            InfoChip(
                text = outcome.status,
                compact = true,
                monospace = true,
                containerColor = chipBg,
                contentColor = dotColor,
            )
        }

        if (!outcome.message.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = outcome.message,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
