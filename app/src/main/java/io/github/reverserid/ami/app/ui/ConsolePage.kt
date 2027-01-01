package io.github.reverserid.ami.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.reverserid.ami.app.ui.components.CopyTextButton
import io.github.reverserid.ami.app.ui.components.DxIcons
import io.github.reverserid.ami.app.ui.components.InlineBanner
import io.github.reverserid.ami.app.ui.components.InfoChip
import io.github.reverserid.ami.app.ui.components.SelectableChip
import io.github.reverserid.ami.app.ui.components.eventTypeBadgeColors
import io.github.reverserid.ami.proto.DxEvent
import io.github.reverserid.ami.proto.DxProto
import org.json.JSONArray
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val EVENT_FILTERS = listOf(
    "All",
    DxProto.EVT_HOOK_HIT,
    DxProto.EVT_LOG,
    DxProto.EVT_ERROR,
    DxProto.EVT_EVAL,
    DxProto.EVT_SYSTEM,
)

private val SystemChipGray = Color(0xFF6E6E73)

@Composable
fun ConsolePage(
    events: List<DxEvent>,
    nowMs: Long,
    topPadding: Dp,
    bottomPadding: Dp,
    onClearEvents: () -> Unit,
    onRefreshEvents: () -> Unit,
) {
    var selectedFilter by rememberSaveable { mutableStateOf("All") }
    var autoScroll by rememberSaveable { mutableStateOf(true) }
    var frozenEvents by remember { mutableStateOf<List<DxEvent>?>(null) }
    var clearedBeforeTs by remember { mutableLongStateOf(0L) }
    var clearNoticeVisible by remember { mutableStateOf(false) }
    var inspectedEvent by remember { mutableStateOf<DxEvent?>(null) }

    val sourceEvents = if (autoScroll) events else (frozenEvents ?: events)
    val filteredEvents = remember(sourceEvents, selectedFilter, clearedBeforeTs) {
        sourceEvents.filter { event ->
            val afterClear = event.ts > clearedBeforeTs
            val matchesFilter = selectedFilter == "All" || event.type.equals(selectedFilter, ignoreCase = true)
            afterClear && matchesFilter
        }
    }
    val reversedEvents = remember(filteredEvents) { filteredEvents.asReversed() }
    val bufferedCount = if (!autoScroll) (events.size - (frozenEvents?.size ?: 0)).coerceAtLeast(0) else 0

    val listState = rememberLazyListState()

    LaunchedEffect(autoScroll, filteredEvents.size, selectedFilter) {
        if (autoScroll && reversedEvents.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topPadding, bottom = bottomPadding),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .squircleBackground(
                    color = MiuixTheme.colorScheme.surfaceContainer,
                    cornerRadius = 16.dp,
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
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
                        text = "Events",
                        style = MiuixTheme.textStyles.headline1,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    InfoChip(
                        text = filteredEvents.size.toString(),
                        compact = true,
                        containerColor = MiuixTheme.colorScheme.tertiaryContainer,
                        contentColor = MiuixTheme.colorScheme.onTertiaryContainer,
                    )
                    if (!autoScroll) {
                        InfoChip(
                            text = if (bufferedCount > 0) "Paused (+$bufferedCount)" else "Paused",
                            compact = true,
                            containerColor = DxColors.WarningAmber.copy(alpha = 0.16f),
                            contentColor = DxColors.WarningAmber,
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            if (autoScroll) {
                                frozenEvents = events
                                autoScroll = false
                            } else {
                                frozenEvents = null
                                autoScroll = true
                            }
                        },
                        cornerRadius = 10.dp,
                        minWidth = 0.dp,
                        minHeight = 32.dp,
                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        colors = if (autoScroll) {
                            ButtonDefaults.buttonColorsPrimary()
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                    ) {
                        Icon(
                            imageVector = if (autoScroll) DxIcons.Pause else DxIcons.Play,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = if (autoScroll) {
                                MiuixTheme.colorScheme.onPrimary
                            } else {
                                MiuixTheme.colorScheme.onSecondaryVariant
                            },
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (autoScroll) "Pause" else "Resume",
                            style = MiuixTheme.textStyles.footnote2,
                            fontWeight = FontWeight.Medium,
                            color = if (autoScroll) {
                                MiuixTheme.colorScheme.onPrimary
                            } else {
                                MiuixTheme.colorScheme.onSecondaryVariant
                            },
                        )
                    }

                    Button(
                        onClick = {
                            val now = System.currentTimeMillis()
                            clearedBeforeTs = now - 1L
                            frozenEvents = null
                            autoScroll = true
                            onClearEvents()
                            clearNoticeVisible = true
                        },
                        cornerRadius = 10.dp,
                        minWidth = 0.dp,
                        minHeight = 32.dp,
                        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = DxIcons.Trash,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = MiuixTheme.colorScheme.onSecondaryVariant,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "Clear",
                            style = MiuixTheme.textStyles.footnote2,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    Button(
                        onClick = {
                            clearNoticeVisible = false
                            onRefreshEvents()
                        },
                        cornerRadius = 10.dp,
                        minWidth = 0.dp,
                        minHeight = 32.dp,
                        insideMargin = PaddingValues(horizontal = 9.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = DxIcons.Refresh,
                            contentDescription = "Sync events",
                            modifier = Modifier.size(14.dp),
                            tint = MiuixTheme.colorScheme.onSecondaryVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EVENT_FILTERS.forEach { filter ->
                    val accent = when (filter) {
                        DxProto.EVT_HOOK_HIT -> DxColors.HookHitBlue
                        DxProto.EVT_ERROR -> DxColors.ErrorRed
                        DxProto.EVT_EVAL -> DxColors.EvalPurple
                        DxProto.EVT_LOG -> DxColors.LogGreen
                        DxProto.EVT_SYSTEM -> SystemChipGray
                        else -> MiuixTheme.colorScheme.primary
                    }
                    SelectableChip(
                        text = filter,
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                        activeColor = accent,
                        monospace = filter != "All",
                    )
                }
            }

            if (clearNoticeVisible) {
                Spacer(Modifier.height(8.dp))
                InlineBanner(
                    text = "Cleared local view and shared event ring.",
                    isError = false,
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        if (reversedEvents.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (selectedFilter == "All") "No events recorded" else "No $selectedFilter events",
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Hook hits, eval logs, and engine errors stream here in real time. Tap any entry to inspect full JSON. Note: the event ring is shared across engines and MCP clients.",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        } else {
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(
                    items = reversedEvents,
                    key = { "${it.ts}_${it.pid}_${it.type}_${it.raw.hashCode()}" },
                ) { event ->
                    EventLogRow(
                        event = event,
                        nowMs = nowMs,
                        onClick = { inspectedEvent = event },
                    )
                }
            }
        }
    }

    val activeDetail = inspectedEvent
    OverlayDialog(
        show = activeDetail != null,
        title = "Event Payload",
        summary = activeDetail?.let { "${it.type} · ${it.process} (PID ${it.pid})" } ?: "",
        onDismissRequest = { inspectedEvent = null },
    ) {
        if (activeDetail != null) {
            val prettyJson = remember(activeDetail.raw) { prettyPrintJson(activeDetail.raw) }
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val badgeColors = eventTypeBadgeColors(activeDetail.type)
                    InfoChip(
                        text = activeDetail.type,
                        compact = true,
                        monospace = true,
                        containerColor = badgeColors.background,
                        contentColor = badgeColors.accent,
                    )
                    if (!activeDetail.hookId.isNullOrBlank()) {
                        InfoChip(
                            text = activeDetail.hookId,
                            compact = true,
                            monospace = true,
                            containerColor = MiuixTheme.colorScheme.secondaryContainer,
                            contentColor = MiuixTheme.colorScheme.onSurfaceSecondary,
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    Text(
                        text = prettyJson,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CopyTextButton(
                        label = "DxEvent JSON",
                        textToCopy = prettyJson,
                        compact = false,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = "Close",
                        onClick = { inspectedEvent = null },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }
    }
}

@Composable
private fun EventLogRow(
    event: DxEvent,
    nowMs: Long,
    onClick: () -> Unit,
) {
    val badgeColors = eventTypeBadgeColors(event.type)
    val snippet = remember(event.msg, event.hookId, event.raw) { buildEventSnippet(event) }
    val relTime = remember(event.ts, nowMs) { formatRelativeTime(event.ts, nowMs) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .squircleBackground(
                color = MiuixTheme.colorScheme.surfaceContainer,
                cornerRadius = 14.dp,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            InfoChip(
                text = event.type,
                compact = true,
                monospace = true,
                containerColor = badgeColors.background,
                contentColor = badgeColors.accent,
            )
            Text(
                text = event.process,
                modifier = Modifier.weight(1f),
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = relTime,
                style = MiuixTheme.textStyles.footnote2,
                fontFamily = FontFamily.Monospace,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }

        Spacer(Modifier.height(6.dp))

        Text(
            text = snippet,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MiuixTheme.colorScheme.onSurfaceSecondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun buildEventSnippet(event: DxEvent): String {
    val prefix = if (!event.hookId.isNullOrBlank()) "[${event.hookId}] " else ""
    if (!event.msg.isNullOrBlank()) {
        return prefix + event.msg
    }
    return try {
        val obj = JSONObject(event.raw)
        val cls = obj.optString("class", "")
        val method = obj.optString("method", "")
        val result = obj.optString("result", "")
        val error = obj.optString("error", "")
        val args = obj.optJSONArray("args")
        when {
            cls.isNotBlank() && method.isNotBlank() -> {
                val argsStr = if (args != null && args.length() > 0) {
                    (0 until args.length()).joinToString(", ") { i -> args.optString(i) }
                } else {
                    ""
                }
                val retStr = if (result.isNotBlank()) " -> $result" else ""
                "$prefix$cls.$method($argsStr)$retStr"
            }
            error.isNotBlank() -> "$prefix$error"
            result.isNotBlank() -> "$prefix$result"
            else -> event.raw
        }
    } catch (_: Throwable) {
        event.raw
    }
}

private fun prettyPrintJson(raw: String): String {
    return try {
        JSONObject(raw).toString(2)
    } catch (_: Throwable) {
        try {
            JSONArray(raw).toString(2)
        } catch (_: Throwable) {
            raw
        }
    }
}

private fun formatRelativeTime(ts: Long, nowMs: Long): String {
    if (ts <= 0L) return "--"
    val diffSec = ((nowMs - ts) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 5L -> "now"
        diffSec < 60L -> "${diffSec}s ago"
        diffSec < 3600L -> "${diffSec / 60L}m ago"
        diffSec < 86_400L -> "${diffSec / 3600L}h ago"
        else -> "${diffSec / 86_400L}d ago"
    }
}
