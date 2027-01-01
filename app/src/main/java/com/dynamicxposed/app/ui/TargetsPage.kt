package com.dynamicxposed.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dynamicxposed.app.bridge.BridgeController
import com.dynamicxposed.app.ui.components.ChipFlowRow
import com.dynamicxposed.app.ui.components.DxIcons
import com.dynamicxposed.app.ui.components.EditorialSectionHeader
import com.dynamicxposed.app.ui.components.EmptyStateCard
import com.dynamicxposed.app.ui.components.InlineBanner
import com.dynamicxposed.app.ui.components.InfoChip
import com.dynamicxposed.app.ui.components.SelectableChip
import com.dynamicxposed.app.ui.components.StatusDot
import com.dynamicxposed.app.ui.components.runOnMain
import com.dynamicxposed.proto.DxProto
import com.dynamicxposed.proto.EngineReg
import com.dynamicxposed.proto.TargetInfo
import com.dynamicxposed.proto.toStringList
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val QUICK_HOOK_ACTIONS = listOf(
    DxProto.ACTION_LOG,
    DxProto.ACTION_SPOOF,
    DxProto.ACTION_MODIFY_ARGS,
    DxProto.ACTION_COUNT,
)

private val HOOK_ID_ALPHABET = ('a'..'z') + ('0'..'9')

private data class HookSummaryUi(
    val id: String,
    val className: String,
    val method: String,
    val params: List<String>,
    val kind: String,
    val action: String,
    val hits: Int,
    val once: Boolean,
)

private data class EngineCardState(
    val expanded: Boolean = false,
    val hooksLoading: Boolean = false,
    val hooks: List<HookSummaryUi> = emptyList(),
    val hooksError: String? = null,
    val busyHookId: String? = null,
    val selectedAction: String = DxProto.ACTION_LOG,
    val submittingHook: Boolean = false,
    val actionFeedback: String? = null,
    val actionIsError: Boolean = false,
)

@Composable
fun TargetsPage(
    serviceBound: Boolean,
    engines: List<EngineReg>,
    runningTargets: List<TargetInfo>,
    nowMs: Long,
    refreshing: Boolean,
    scrollBehavior: ScrollBehavior,
    contentPadding: PaddingValues,
    onRefresh: () -> Unit,
) {
    val engineStates = remember { mutableStateMapOf<Int, EngineCardState>() }
    val sortedEngines = remember(engines, nowMs) {
        engines.sortedWith(
            compareByDescending<EngineReg> { !it.isStale(nowMs) }
                .thenBy { it.process }
                .thenBy { it.pid },
        )
    }
    val livePids = remember(sortedEngines, nowMs) {
        sortedEngines.filter { !it.isStale(nowMs) }.map { it.pid }.toSet()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        contentPadding = contentPadding,
    ) {
        item(key = "live_engines_header") {
            EditorialSectionHeader(overline = "YUKI · 雪", title = "Live engines")
        }

        if (!serviceBound && sortedEngines.isEmpty()) {
            item(key = "engines_unbound") {
                EmptyStateCard(
                    title = "Waiting for LSPosed service…",
                    description = "Live hook engines appear once LSPosed binds and a scoped app starts.",
                    loading = true,
                )
            }
        } else if (sortedEngines.isEmpty()) {
            item(key = "engines_empty") {
                EmptyStateCard(
                    title = "No live engines",
                    description = "Launch a scoped target app to attach a DynamicXposed hook engine.",
                    loading = refreshing,
                )
            }
        } else {
            items(
                count = sortedEngines.size,
                key = { idx -> "engine_${sortedEngines[idx].pid}" },
            ) { idx ->
                val engine = sortedEngines[idx]
                val state = engineStates[engine.pid] ?: EngineCardState()
                val alive = !engine.isStale(nowMs)

                EngineRegCard(
                    engine = engine,
                    alive = alive,
                    state = state,
                    updateState = { transform ->
                        val current = engineStates[engine.pid] ?: EngineCardState()
                        engineStates[engine.pid] = transform(current)
                    },
                )
            }
        }

        item(key = "lspd_targets_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                EditorialSectionHeader(overline = "YUKI · 雪", title = "LSPosed targets")
                Row(
                    modifier = Modifier.padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (serviceBound && runningTargets.isNotEmpty()) {
                        InfoChip(
                            text = "${runningTargets.size} running",
                            compact = true,
                            containerColor = MiuixTheme.colorScheme.secondaryContainer,
                            contentColor = MiuixTheme.colorScheme.onSurfaceSecondary,
                        )
                    }
                    TextButton(
                        text = "Refresh",
                        onClick = onRefresh,
                        enabled = !refreshing,
                        minWidth = 0.dp,
                        minHeight = 28.dp,
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        textStyle = MiuixTheme.textStyles.footnote2,
                    )
                }
            }
        }

        if (!serviceBound) {
            item(key = "targets_unbound") {
                EmptyStateCard(
                    title = "Service not bound",
                    description = "LSPosed running targets become available when the XposedService connects.",
                    loading = true,
                )
            }
        } else if (runningTargets.isEmpty()) {
            item(key = "targets_empty") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    cornerRadius = CardDefaults.CornerRadius,
                    insideMargin = PaddingValues(16.dp),
                ) {
                    Text(
                        text = "No running hooked processes",
                        style = MiuixTheme.textStyles.main,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Scoped target processes currently reported by LSPosed will be listed here.",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        } else {
            item(key = "targets_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    cornerRadius = CardDefaults.CornerRadius,
                    insideMargin = PaddingValues(16.dp),
                ) {
                    runningTargets.forEachIndexed { index, target ->
                        if (index > 0) {
                            Spacer(Modifier.height(12.dp))
                            HorizontalDivider()
                            Spacer(Modifier.height(12.dp))
                        }
                        RunningTargetRow(
                            target = target,
                            hasLiveEngine = target.pid in livePids,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineRegCard(
    engine: EngineReg,
    alive: Boolean,
    state: EngineCardState,
    updateState: ((EngineCardState) -> EngineCardState) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val classInput = rememberTextFieldState(initialText = "")
    val methodInput = rememberTextFieldState(initialText = "")
    val spoofInput = rememberTextFieldState(initialText = "")
    val argModsInput = rememberTextFieldState(initialText = "")

    val fetchHooks: () -> Unit = {
        updateState { it.copy(hooksLoading = true, hooksError = null) }
        val target = JSONObject().put("pid", engine.pid)
        BridgeController.sendCommand(
            targetJson = target,
            cmd = DxProto.CMD_LIST_HOOKS,
            extra = JSONObject(),
            timeoutMs = DxProto.CMD_TIMEOUT_MS,
        ) { results ->
            val (parsedHooks, err) = parseListHooksResult(results)
            runOnMain {
                updateState {
                    it.copy(
                        hooksLoading = false,
                        hooks = parsedHooks,
                        hooksError = err,
                    )
                }
            }
        }
    }

    val toggleExpand: () -> Unit = {
        val nextExpanded = !state.expanded
        updateState { it.copy(expanded = nextExpanded) }
        if (nextExpanded && !state.hooksLoading) {
            updateState { it.copy(hooksLoading = true, hooksError = null) }
            val target = JSONObject().put("pid", engine.pid)
            BridgeController.sendCommand(
                targetJson = target,
                cmd = DxProto.CMD_LIST_HOOKS,
                extra = JSONObject(),
                timeoutMs = DxProto.CMD_TIMEOUT_MS,
            ) { results ->
                val (parsedHooks, err) = parseListHooksResult(results)
                runOnMain {
                    updateState {
                        it.copy(
                            hooksLoading = false,
                            hooks = parsedHooks,
                            hooksError = err,
                        )
                    }
                }
            }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 10.dp),
        cornerRadius = CardDefaults.CornerRadius,
        insideMargin = PaddingValues(16.dp),
    ) {
        val headerInteraction = remember { MutableInteractionSource() }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = headerInteraction,
                    indication = null,
                    onClick = toggleExpand,
                ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(
                    active = alive,
                    activeColor = DxColors.StatusGreen,
                    inactiveColor = DxColors.StatusRed,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = engine.process,
                        style = MiuixTheme.textStyles.headline1,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "PID ${engine.pid} · ${engine.packageName}",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    InfoChip(
                        text = "API ${engine.api}",
                        compact = true,
                        containerColor = if (alive) {
                            MiuixTheme.colorScheme.tertiaryContainer
                        } else {
                            MiuixTheme.colorScheme.secondaryContainer
                        },
                        contentColor = if (alive) {
                            MiuixTheme.colorScheme.onTertiaryContainer
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                    Icon(
                        imageVector = if (state.expanded) DxIcons.ChevronUp else DxIcons.ChevronDown,
                        contentDescription = if (state.expanded) "Collapse" else "Expand",
                        modifier = Modifier.size(16.dp),
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = "${engine.framework} ${engine.frameworkVersion} · Module v${engine.moduleVersion} · ${if (alive) "Alive" else "Stale"}",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceContainerVariant,
            )
        }

        AnimatedVisibility(visible = state.expanded) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Active Hooks (${state.hooks.size})",
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    TextButton(
                        text = "Sync",
                        onClick = fetchHooks,
                        enabled = !state.hooksLoading,
                        minWidth = 0.dp,
                        minHeight = 28.dp,
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        textStyle = MiuixTheme.textStyles.footnote2,
                    )
                }

                Spacer(Modifier.height(8.dp))

                when {
                    state.hooksLoading -> {
                        Text(
                            text = "Querying engine hooks…",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    state.hooksError != null -> {
                        InlineBanner(text = state.hooksError, isError = true)
                    }
                    state.hooks.isEmpty() -> {
                        Text(
                            text = "No hooks installed in this process.",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    else -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.hooks.forEach { hook ->
                                HookRowItem(
                                    hook = hook,
                                    busy = state.busyHookId == hook.id,
                                    onUnhook = {
                                        updateState { it.copy(busyHookId = hook.id, actionFeedback = null) }
                                        val target = JSONObject().put("pid", engine.pid)
                                        val extra = JSONObject().put("hookId", hook.id)
                                        BridgeController.sendCommand(
                                            targetJson = target,
                                            cmd = DxProto.CMD_UNHOOK,
                                            extra = extra,
                                            timeoutMs = DxProto.CMD_TIMEOUT_MS,
                                        ) { results ->
                                            val (ok, msg) = parseSimpleCommandResult(results, "Removed ${hook.id}")
                                            runOnMain {
                                                updateState { current ->
                                                    current.copy(
                                                        busyHookId = null,
                                                        actionFeedback = msg,
                                                        actionIsError = !ok,
                                                        hooks = if (ok) current.hooks.filterNot { it.id == hook.id } else current.hooks,
                                                    )
                                                }
                                                if (ok) {
                                                    fetchHooks()
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Quick Hook",
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    TextButton(
                        text = "Reset",
                        onClick = {
                            classInput.clearText()
                            methodInput.clearText()
                            spoofInput.clearText()
                            argModsInput.clearText()
                            updateState {
                                it.copy(
                                    selectedAction = DxProto.ACTION_LOG,
                                    actionFeedback = null,
                                    actionIsError = false,
                                )
                            }
                        },
                        minWidth = 0.dp,
                        minHeight = 28.dp,
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        textStyle = MiuixTheme.textStyles.footnote2,
                    )
                }

                Spacer(Modifier.height(8.dp))

                val fieldStyle = MiuixTheme.textStyles.body2.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                )

                TextField(
                    state = classInput,
                    modifier = Modifier.fillMaxWidth(),
                    label = "Target class (e.g. com.example.Api)",
                    useLabelAsPlaceholder = true,
                    enabled = !state.submittingHook,
                    textStyle = fieldStyle,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Next,
                        keyboardType = KeyboardType.Ascii,
                    ),
                    lineLimits = TextFieldLineLimits.SingleLine,
                )

                Spacer(Modifier.height(8.dp))

                TextField(
                    state = methodInput,
                    modifier = Modifier.fillMaxWidth(),
                    label = "Method name (blank = constructor)",
                    useLabelAsPlaceholder = true,
                    enabled = !state.submittingHook,
                    textStyle = fieldStyle,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Done,
                        keyboardType = KeyboardType.Ascii,
                    ),
                    onKeyboardAction = { focusManager.clearFocus() },
                    lineLimits = TextFieldLineLimits.SingleLine,
                )

                Spacer(Modifier.height(10.dp))

                Text(
                    text = "Action",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(6.dp))

                ChipFlowRow(horizontalSpacing = 8.dp, verticalSpacing = 8.dp) {
                    QUICK_HOOK_ACTIONS.forEach { action ->
                        SelectableChip(
                            text = action,
                            selected = state.selectedAction == action,
                            onClick = {
                                updateState { it.copy(selectedAction = action, actionFeedback = null) }
                            },
                            activeColor = actionAccentColor(action),
                            monospace = true,
                        )
                    }
                }

                if (state.selectedAction == DxProto.ACTION_SPOOF) {
                    Spacer(Modifier.height(8.dp))
                    TextField(
                        state = spoofInput,
                        modifier = Modifier.fillMaxWidth(),
                        label = "Spoof return value (JSON literal: true, 42, \"ok\")",
                        useLabelAsPlaceholder = true,
                        enabled = !state.submittingHook,
                        textStyle = fieldStyle,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        onKeyboardAction = { focusManager.clearFocus() },
                        lineLimits = TextFieldLineLimits.SingleLine,
                    )
                }

                if (state.selectedAction == DxProto.ACTION_MODIFY_ARGS) {
                    Spacer(Modifier.height(8.dp))
                    TextField(
                        state = argModsInput,
                        modifier = Modifier.fillMaxWidth(),
                        label = "Arg mods (index=value, e.g. 0=hacked)",
                        useLabelAsPlaceholder = true,
                        enabled = !state.submittingHook,
                        textStyle = fieldStyle,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        onKeyboardAction = { focusManager.clearFocus() },
                        lineLimits = TextFieldLineLimits.SingleLine,
                    )
                }

                Spacer(Modifier.height(12.dp))

                val submitQuickHook: () -> Unit = {
                    val cls = classInput.text.toString().trim()
                    val method = methodInput.text.toString().trim()
                    val action = state.selectedAction
                    val spoofVal = spoofInput.text.toString().trim()
                    val argModsRaw = argModsInput.text.toString().trim()

                    when {
                        cls.isEmpty() -> {
                            updateState { it.copy(actionFeedback = "Class name is required.", actionIsError = true) }
                        }
                        action == DxProto.ACTION_SPOOF && spoofVal.isEmpty() -> {
                            updateState { it.copy(actionFeedback = "Enter a return value for spoof action.", actionIsError = true) }
                        }
                        action == DxProto.ACTION_MODIFY_ARGS && argModsRaw.isEmpty() -> {
                            updateState { it.copy(actionFeedback = "Enter at least one arg mod (e.g. 0=value).", actionIsError = true) }
                        }
                        else -> {
                            focusManager.clearFocus()
                            val hookId = generateUiHookId()
                            val spec = JSONObject().apply {
                                put("id", hookId)
                                put("class", cls)
                                if (method.isNotEmpty()) {
                                    put("method", method)
                                    put("kind", DxProto.KIND_METHOD)
                                } else {
                                    put("kind", DxProto.KIND_CTOR)
                                }
                                put("action", action)
                                put("logArgs", action != DxProto.ACTION_COUNT)
                                put("logResult", true)
                                if (action == DxProto.ACTION_SPOOF) {
                                    put("returnJson", spoofVal)
                                }
                                if (action == DxProto.ACTION_MODIFY_ARGS) {
                                    put("argMods", parseArgMods(argModsRaw))
                                }
                            }
                            val extra = JSONObject().put("spec", spec)
                            val target = JSONObject().put("pid", engine.pid)
                            updateState {
                                it.copy(
                                    submittingHook = true,
                                    actionFeedback = "Installing $hookId…",
                                    actionIsError = false,
                                )
                            }
                            BridgeController.sendCommand(
                                targetJson = target,
                                cmd = DxProto.CMD_HOOK,
                                extra = extra,
                                timeoutMs = DxProto.CMD_TIMEOUT_MS,
                            ) { results ->
                                val (ok, msg) = parseHookInstallResult(results, hookId)
                                runOnMain {
                                    updateState {
                                        it.copy(
                                            submittingHook = false,
                                            actionFeedback = msg,
                                            actionIsError = !ok,
                                        )
                                    }
                                    if (ok) {
                                        fetchHooks()
                                    }
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = submitQuickHook,
                    enabled = !state.submittingHook && alive,
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 14.dp,
                    minHeight = 42.dp,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(
                        text = if (state.submittingHook) "Installing…" else "Hook it",
                        style = MiuixTheme.textStyles.button,
                        color = MiuixTheme.colorScheme.onPrimary,
                    )
                }

                if (state.actionFeedback != null) {
                    Spacer(Modifier.height(10.dp))
                    InlineBanner(
                        text = state.actionFeedback,
                        isError = state.actionIsError,
                    )
                }
            }
        }
    }
}

@Composable
private fun HookRowItem(
    hook: HookSummaryUi,
    busy: Boolean,
    onUnhook: () -> Unit,
) {
    val accent = actionAccentColor(hook.action)
    val bg = accent.copy(alpha = 0.14f)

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
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = hook.id,
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                InfoChip(
                    text = hook.action,
                    compact = true,
                    monospace = true,
                    containerColor = bg,
                    contentColor = accent,
                )
                InfoChip(
                    text = "${hook.hits} hits",
                    compact = true,
                    containerColor = MiuixTheme.colorScheme.secondaryContainer,
                    contentColor = MiuixTheme.colorScheme.onSurfaceSecondary,
                )
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onUnhook,
                enabled = !busy,
                cornerRadius = 10.dp,
                minWidth = 0.dp,
                minHeight = 30.dp,
                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                colors = ButtonDefaults.buttonColors(
                    color = MiuixTheme.colorScheme.errorContainer,
                    contentColor = MiuixTheme.colorScheme.error,
                ),
            ) {
                Text(
                    text = if (busy) "…" else "Unhook",
                    style = MiuixTheme.textStyles.footnote2,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.error,
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        val paramText = hook.params.joinToString(", ")
        val signature = if (hook.kind == DxProto.KIND_CTOR || hook.method.isBlank()) {
            "new ${hook.className}($paramText)"
        } else {
            "${hook.className}.${hook.method}($paramText)"
        }
        Text(
            text = signature,
            style = MiuixTheme.textStyles.footnote2,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RunningTargetRow(
    target: TargetInfo,
    hasLiveEngine: Boolean,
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
            StatusDot(active = true, size = 8.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = target.processName,
                    style = MiuixTheme.textStyles.main,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "PID ${target.pid} · UID ${target.uid} · v${target.versionCode}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        InfoChip(
            text = if (hasLiveEngine) "Engine active" else "Hooked",
            compact = true,
            containerColor = if (hasLiveEngine) {
                DxColors.StatusGreen.copy(alpha = 0.15f)
            } else {
                MiuixTheme.colorScheme.secondaryContainer
            },
            contentColor = if (hasLiveEngine) {
                DxColors.StatusGreen
            } else {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            },
        )
    }
}

@Composable
private fun actionAccentColor(action: String) = when (action) {
    DxProto.ACTION_SPOOF -> DxColors.EvalPurple
    DxProto.ACTION_MODIFY_ARGS -> DxColors.WarningAmber
    DxProto.ACTION_COUNT -> DxColors.StatusGreen
    else -> DxColors.HookHitBlue
}

private fun generateUiHookId(): String {
    val suffix = (1..6).map { HOOK_ID_ALPHABET.random() }.joinToString("")
    return "ui-$suffix"
}

private fun parseArgMods(raw: String): JSONObject {
    val obj = JSONObject()
    raw.split(',', ';').forEach { entry ->
        val idx = entry.indexOf('=')
        if (idx > 0) {
            val key = entry.substring(0, idx).trim()
            val value = entry.substring(idx + 1).trim()
            if (key.isNotEmpty()) {
                obj.put(key, value)
            }
        }
    }
    return obj
}

private fun parseListHooksResult(results: List<JSONObject>): Pair<List<HookSummaryUi>, String?> {
    if (results.isEmpty()) {
        return emptyList<HookSummaryUi>() to "No response from engine."
    }
    val first = results.firstOrNull() ?: return emptyList<HookSummaryUi>() to "No response from engine."
    val ok = first.optBoolean("ok", false)
    if (!ok) {
        val err = first.optString("error", "").ifBlank { "Engine rejected list_hooks." }
        return emptyList<HookSummaryUi>() to err
    }
    val data = first.optJSONObject("data") ?: return emptyList<HookSummaryUi>() to null
    val array = data.optJSONArray("hooks") ?: return emptyList<HookSummaryUi>() to null
    val list = buildList {
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            add(
                HookSummaryUi(
                    id = o.optString("id", "?"),
                    className = o.optString("class", "?"),
                    method = o.optString("method", ""),
                    params = o.optJSONArray("params")?.toStringList().orEmpty(),
                    kind = o.optString("kind", DxProto.KIND_METHOD),
                    action = o.optString("action", DxProto.ACTION_LOG),
                    hits = o.optInt("hits", 0),
                    once = o.optBoolean("once", false),
                ),
            )
        }
    }
    return list to null
}

private fun parseHookInstallResult(results: List<JSONObject>, hookId: String): Pair<Boolean, String> {
    if (results.isEmpty()) {
        return false to "Engine did not respond (process may have exited)."
    }
    val first = results.first()
    val ok = first.optBoolean("ok", false)
    if (!ok) {
        val err = first.optString("error", "").ifBlank { "Failed to install hook." }
        return false to err
    }
    val data = first.optJSONObject("data")
    val resolved = data?.optJSONObject("resolved")
    val execCount = resolved?.optInt("executables", 0) ?: 0
    val installedArr = data?.optJSONArray("installed")
    val installedLabel = if (installedArr != null && installedArr.length() > 0) {
        installedArr.toStringList().joinToString(", ")
    } else {
        hookId
    }
    val summary = if (execCount > 0) {
        "Installed $installedLabel ($execCount method match${if (execCount == 1) "" else "es"})."
    } else {
        "Installed $installedLabel."
    }
    return true to summary
}

private fun parseSimpleCommandResult(results: List<JSONObject>, successFallback: String): Pair<Boolean, String> {
    if (results.isEmpty()) {
        return false to "No response from engine."
    }
    val first = results.first()
    val ok = first.optBoolean("ok", false)
    return if (ok) {
        true to successFallback
    } else {
        false to first.optString("error", "").ifBlank { "Command failed." }
    }
}
