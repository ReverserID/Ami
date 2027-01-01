package com.dynamicxposed.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dynamicxposed.R
import com.dynamicxposed.app.ui.components.CardDetailRow
import com.dynamicxposed.app.ui.components.ChipFlowRow
import com.dynamicxposed.app.ui.components.CodeBox
import com.dynamicxposed.app.ui.components.CopyTextButton
import com.dynamicxposed.app.ui.components.DxIcons
import com.dynamicxposed.app.ui.components.EditorialStat
import com.dynamicxposed.app.ui.components.InlineBanner
import com.dynamicxposed.app.ui.components.InlineLoadingRow
import com.dynamicxposed.app.ui.components.InfoChip
import com.dynamicxposed.app.ui.components.SectionCard
import com.dynamicxposed.app.ui.components.StatusDot
import com.dynamicxposed.proto.BridgeState
import com.dynamicxposed.proto.FrameworkInfo
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun StatusPage(
    serviceBound: Boolean,
    serviceApiVersion: Int?,
    frameworkInfo: FrameworkInfo?,
    scopeList: List<String>,
    bridgeState: BridgeState,
    scrollBehavior: ScrollBehavior,
    contentPadding: PaddingValues,
    onToggleBridge: (Boolean) -> Unit,
    onRegenerateToken: () -> Unit,
    onAddScope: (String, (Boolean, String?) -> Unit) -> Unit,
    onRemoveScope: (String) -> Unit,
    onRefreshScope: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        contentPadding = contentPadding,
    ) {
        item(key = "brand_banner") {
            BrandBannerCard()
        }
        item(key = "status_strip") {
            StatusStrip(
                serviceBound = serviceBound,
                apiVersion = serviceApiVersion,
                frameworkName = frameworkInfo?.name,
                bridgeState = bridgeState,
            )
        }
        item(key = "hero_framework") {
            FrameworkHeroCard(
                serviceBound = serviceBound,
                serviceApiVersion = serviceApiVersion,
                frameworkInfo = frameworkInfo,
            )
        }
        item(key = "bridge_section") {
            BridgeStatusCard(
                bridgeState = bridgeState,
                onToggleBridge = onToggleBridge,
                onRegenerateToken = onRegenerateToken,
            )
        }
        item(key = "scope_section") {
            ScopeCard(
                serviceBound = serviceBound,
                scopeList = scopeList,
                onAddScope = onAddScope,
                onRemoveScope = onRemoveScope,
                onRefreshScope = onRefreshScope,
            )
        }
    }
}

@Composable
private fun FrameworkHeroCard(
    serviceBound: Boolean,
    serviceApiVersion: Int?,
    frameworkInfo: FrameworkInfo?,
) {
    SectionCard(
        title = "Xposed Framework",
        insideMargin = PaddingValues(16.dp),
    ) {
        if (!serviceBound) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(
                        active = false,
                        activeColor = DxColors.StatusGreen,
                        inactiveColor = DxColors.StatusRed,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "Service Unbound",
                        style = MiuixTheme.textStyles.title3,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                }
                InfoChip(
                    text = "OFFLINE",
                    containerColor = MiuixTheme.colorScheme.errorContainer,
                    contentColor = MiuixTheme.colorScheme.error,
                    compact = true,
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleBackground(
                        color = MiuixTheme.colorScheme.surfaceContainerHigh,
                        cornerRadius = 12.dp,
                    )
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.5.dp,
                    size = 24.dp,
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Waiting for LSPosed service…",
                        style = MiuixTheme.textStyles.main,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Ensure LSPosed (>= 2.1.0, API 102) is installed and DynamicXposed is enabled.",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        } else {
            val fwName = frameworkInfo?.name ?: "LSPosed"
            val fwVersion = frameworkInfo?.version ?: "Connected"
            val apiNum = frameworkInfo?.api ?: serviceApiVersion ?: 102

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(active = true)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = fwName,
                            style = MiuixTheme.textStyles.title2,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        val versionLine = if (frameworkInfo != null && frameworkInfo.versionCode > 0L) {
                            "Version $fwVersion (${frameworkInfo.versionCode})"
                        } else {
                            "Version $fwVersion"
                        }
                        Text(
                            text = versionLine,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                InfoChip(
                    text = "API $apiNum",
                    containerColor = MiuixTheme.colorScheme.tertiaryContainer,
                    contentColor = MiuixTheme.colorScheme.onTertiaryContainer,
                )
            }

            Spacer(Modifier.height(14.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(active = true, size = 7.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Service bound",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                )
            }

            val rawProps = frameworkInfo?.props.orEmpty()
            val propLabels = remember(rawProps) { formatFrameworkProps(rawProps) }
            if (propLabels.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                ChipFlowRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
                    propLabels.forEach { prop ->
                        val isRemote = prop == "REMOTE"
                        InfoChip(
                            text = prop,
                            compact = true,
                            containerColor = if (isRemote) {
                                MiuixTheme.colorScheme.tertiaryContainer
                            } else {
                                MiuixTheme.colorScheme.secondaryContainer
                            },
                            contentColor = if (isRemote) {
                                MiuixTheme.colorScheme.onTertiaryContainer
                            } else {
                                MiuixTheme.colorScheme.onSurfaceSecondary
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BridgeStatusCard(
    bridgeState: BridgeState,
    onToggleBridge: (Boolean) -> Unit,
    onRegenerateToken: () -> Unit,
) {
    var tokenVisible by remember { mutableStateOf(false) }
    var tokenNotice by remember { mutableStateOf<String?>(null) }

    val directUrl = "http://${bridgeState.hostAddress ?: "<device-ip>"}:${bridgeState.port}"
    val adbCommand = if (bridgeState.bindAll) directUrl else "adb forward tcp:${bridgeState.port} tcp:${bridgeState.port}"
    val tokenText = bridgeState.token

    SectionCard(
        title = "HTTP Bridge",
        insideMargin = PaddingValues(16.dp),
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
                StatusDot(active = bridgeState.running)
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        text = if (bridgeState.running) "Bridge Running" else "Bridge Stopped",
                        style = MiuixTheme.textStyles.headline1,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (bridgeState.running) {
                            if (bridgeState.bindAll) "${bridgeState.hostAddress ?: "0.0.0.0"}:${bridgeState.port} · LAN HTTP/1.1" else "127.0.0.1:${bridgeState.port} · Localhost HTTP/1.1"
                        } else {
                            "Enable to serve MCP requests (adb forward or direct LAN)"
                        },
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = bridgeState.running,
                onCheckedChange = onToggleBridge,
            )
        }

        if (!bridgeState.lastError.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            InlineBanner(
                text = bridgeState.lastError,
                isError = true,
            )
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))

        CardDetailRow(
            label = "Port",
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

        Spacer(Modifier.height(14.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Auth Token",
                style = MiuixTheme.textStyles.main,
                color = MiuixTheme.colorScheme.onSurface,
            )
            InfoChip(
                text = if (bridgeState.tokenEnabled) "REQUIRED" else "DISABLED",
                compact = true,
                containerColor = if (bridgeState.tokenEnabled) {
                    MiuixTheme.colorScheme.tertiaryContainer
                } else {
                    MiuixTheme.colorScheme.secondaryContainer
                },
                contentColor = if (bridgeState.tokenEnabled) {
                    MiuixTheme.colorScheme.onTertiaryContainer
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
            )
        }

        Spacer(Modifier.height(8.dp))

        val displayedToken = when {
            tokenText.isNullOrEmpty() -> "Not generated yet"
            tokenVisible -> tokenText
            else -> "•".repeat(tokenText.length.coerceIn(16, 24))
        }

        CodeBox(
            text = displayedToken,
            fontSizeSp = 13f,
        )

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = { tokenVisible = !tokenVisible },
                enabled = !tokenText.isNullOrEmpty(),
                modifier = Modifier.weight(1f),
                cornerRadius = 12.dp,
                minWidth = 0.dp,
                minHeight = 36.dp,
                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = if (tokenVisible) DxIcons.EyeOff else DxIcons.Eye,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = MiuixTheme.colorScheme.onSecondaryVariant,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (tokenVisible) "Hide" else "Show",
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                )
            }

            CopyTextButton(
                label = "DynamicXposed token",
                textToCopy = tokenText.orEmpty(),
                modifier = Modifier.weight(1f),
                compact = true,
            )

            Button(
                onClick = {
                    onRegenerateToken()
                    tokenVisible = true
                    tokenNotice = "Generated a new bridge token."
                },
                modifier = Modifier.weight(1.15f),
                cornerRadius = 12.dp,
                minWidth = 0.dp,
                minHeight = 36.dp,
                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = DxIcons.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MiuixTheme.colorScheme.onSecondaryVariant,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Regen",
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        if (tokenNotice != null) {
            Spacer(Modifier.height(8.dp))
            InlineBanner(text = tokenNotice!!, isError = false)
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (bridgeState.bindAll) "Direct URL" else "ADB Forward Command",
                    style = MiuixTheme.textStyles.main,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (bridgeState.bindAll) "Connect dxmcp directly — no adb needed" else "Run on host before connecting dxmcp",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.width(8.dp))
            CopyTextButton(
                label = if (bridgeState.bindAll) "direct URL" else "adb forward command",
                textToCopy = adbCommand,
                compact = true,
            )
        }

        Spacer(Modifier.height(8.dp))
        CodeBox(
            text = adbCommand,
            fontSizeSp = 12f,
        )
    }
}

@Composable
private fun ScopeCard(
    serviceBound: Boolean,
    scopeList: List<String>,
    onAddScope: (String, (Boolean, String?) -> Unit) -> Unit,
    onRemoveScope: (String) -> Unit,
    onRefreshScope: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val packageInput = rememberTextFieldState(initialText = "")
    var scopeBusy by remember { mutableStateOf(false) }
    var feedbackText by remember { mutableStateOf<String?>(null) }
    var feedbackIsError by remember { mutableStateOf(false) }

    val submitPackage: () -> Unit = {
        val pkg = packageInput.text.toString().trim()
        when {
            pkg.isEmpty() || !pkg.contains('.') || pkg.contains(' ') -> {
                feedbackText = "Enter a valid Android package name (e.g. com.example.app)."
                feedbackIsError = true
            }
            else -> {
                focusManager.clearFocus()
                scopeBusy = true
                feedbackText = "Adding $pkg to scope…"
                feedbackIsError = false
                onAddScope(pkg) { ok, err ->
                    scopeBusy = false
                    if (ok) {
                        packageInput.clearText()
                        feedbackText = if (err != null && err.contains("root")) {
                            "Added $pkg instantly via root — no approval needed. Relaunch the app to hook it."
                        } else {
                            "Added $pkg to module scope."
                        }
                        feedbackIsError = false
                    } else {
                        feedbackText = err?.takeIf { it.isNotBlank() } ?: "Scope request was declined or timed out."
                        feedbackIsError = true
                    }
                }
            }
        }
    }

    SectionCard(
        title = "Module Scope",
        insideMargin = PaddingValues(16.dp),
    ) {
        if (!serviceBound) {
            Text(
                text = "Scoped Packages",
                style = MiuixTheme.textStyles.main,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(10.dp))
            InlineLoadingRow(text = "Waiting for LSPosed service to read or update scope…")
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Manage scoped target apps here once LSPosed connects, or configure them in LSPosed Manager.",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Scoped Packages",
                        style = MiuixTheme.textStyles.headline1,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.width(8.dp))
                    InfoChip(
                        text = scopeList.size.toString(),
                        compact = true,
                        containerColor = MiuixTheme.colorScheme.tertiaryContainer,
                        contentColor = MiuixTheme.colorScheme.onTertiaryContainer,
                    )
                }
                TextButton(
                    text = "Refresh",
                    onClick = onRefreshScope,
                    enabled = !scopeBusy,
                    minWidth = 0.dp,
                    minHeight = 32.dp,
                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                    textStyle = MiuixTheme.textStyles.footnote1,
                )
            }

            Spacer(Modifier.height(12.dp))

            if (scopeList.isEmpty()) {
                Text(
                    text = "No apps in scope yet. Add a package below or select targets in LSPosed Manager.",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                ChipFlowRow(horizontalSpacing = 8.dp, verticalSpacing = 8.dp) {
                    scopeList.forEach { pkg ->
                        ScopePackageChip(
                            packageName = pkg,
                            enabled = !scopeBusy,
                            onRemove = {
                                onRemoveScope(pkg)
                                feedbackText = "Removed $pkg from scope."
                                feedbackIsError = false
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            HorizontalDivider()
            Spacer(Modifier.height(14.dp))

            Text(
                text = "Add Package",
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextField(
                    state = packageInput,
                    modifier = Modifier.weight(1f),
                    label = "com.example.target",
                    useLabelAsPlaceholder = true,
                    enabled = !scopeBusy,
                    textStyle = MiuixTheme.textStyles.body2.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                    ),
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Done,
                        keyboardType = KeyboardType.Ascii,
                    ),
                    onKeyboardAction = {
                        submitPackage()
                    },
                    lineLimits = TextFieldLineLimits.SingleLine,
                )
                Button(
                    onClick = submitPackage,
                    enabled = !scopeBusy && packageInput.text.isNotBlank(),
                    cornerRadius = 14.dp,
                    minHeight = 44.dp,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
                ) {
                    if (scopeBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            size = 16.dp,
                        )
                    } else {
                        Icon(
                            imageVector = DxIcons.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MiuixTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Add",
                            style = MiuixTheme.textStyles.button,
                            color = MiuixTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = "Approval dialog appears in LSPosed.",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )

            if (feedbackText != null) {
                Spacer(Modifier.height(10.dp))
                InlineBanner(
                    text = feedbackText!!,
                    isError = feedbackIsError,
                )
            }
        }
    }
}

@Composable
private fun ScopePackageChip(
    packageName: String,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = packageName,
            style = MiuixTheme.textStyles.footnote1,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(4.dp))
        IconButton(
            onClick = onRemove,
            enabled = enabled,
            modifier = Modifier.size(26.dp),
            minWidth = 26.dp,
            minHeight = 26.dp,
            cornerRadius = 13.dp,
        ) {
            Icon(
                imageVector = DxIcons.Close,
                contentDescription = "Remove $packageName",
                modifier = Modifier.size(13.dp),
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

private fun formatFrameworkProps(props: List<String>): List<String> {
    val result = linkedSetOf<String>()
    for (raw in props) {
        val upper = raw.uppercase()
        when {
            "REMOTE" in upper -> result.add("REMOTE")
            "SYSTEM" in upper -> result.add("SYSTEM")
            "API_PROTECTION" in upper -> result.add("API_PROTECTION")
            raw.isNotBlank() -> result.add(raw.removePrefix("PROP_CAP_").removePrefix("PROP_RT_"))
        }
    }
    if (result.isEmpty()) {
        result.add("STANDARD")
    }
    return result.toList()
}

/**
 * Editorial hero: full-bleed lo-fi banner, serif wordmark overlaid at the bottom,
 * letterspaced overline and the Reverser.ID mark as a floating chip. Magazine cover energy.
 */
@Composable
private fun BrandBannerCard() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .height(252.dp),
    ) {
        Image(
            painter = painterResource(R.drawable.banner_soft),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = Alignment.CenterEnd,
            modifier = Modifier.matchParentSize(),
        )
        // Bottom-up scrim so serif type reads on the artwork.
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0x00FAF7F2),
                            Color(0x00FAF7F2),
                            Color(0xCCFAF7F2),
                            Color(0xF7FAF7F2),
                        ),
                    ),
                ),
        )
        // Floating logo chip, top-right.
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 14.dp, end = 16.dp)
                .size(40.dp)
                .clip(CircleShape)
                .background(Color(0xF2FFFFFF)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_logo_foreground),
                contentDescription = "Reverser.ID logo",
                modifier = Modifier.size(26.dp),
            )
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 20.dp, bottom = 16.dp, end = 20.dp),
        ) {
            Text(
                text = "REVERSER.ID EDITION · 雪",
                style = MiuixTheme.textStyles.footnote2,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 2.2.sp,
                color = Color(0xFFB04A52),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Yuki",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 40.sp,
                color = Color(0xFF2B2529),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Silent like snow — dynamic hooking for LSPosed",
                style = MiuixTheme.textStyles.body2,
                color = Color(0xFF6E646A),
            )
        }
    }
}

/** Magazine-style status strip: three serif stats separated by hairlines. */
@Composable
private fun StatusStrip(
    serviceBound: Boolean,
    apiVersion: Int?,
    frameworkName: String?,
    bridgeState: BridgeState,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EditorialStat(
            value = if (serviceBound) (frameworkName ?: "Bound") else "Offline",
            label = if (serviceBound) "framework" else "service",
            modifier = Modifier.weight(1.1f),
        )
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(34.dp)
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        )
        EditorialStat(
            value = if (serviceBound) "API ${apiVersion ?: 102}" else "—",
            label = "libxposed",
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp),
        )
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(34.dp)
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        )
        EditorialStat(
            value = if (bridgeState.running) ":${bridgeState.port}" else "Off",
            label = if (bridgeState.running) (if (bridgeState.bindAll) "bridge · LAN" else "bridge") else "bridge",
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp),
        )
    }
}
