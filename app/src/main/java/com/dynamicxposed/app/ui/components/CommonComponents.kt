package com.dynamicxposed.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dynamicxposed.R
import com.dynamicxposed.app.ui.DxColors
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Shared main-thread Handler for posting background callbacks (e.g. BridgeController.sendCommand) back into Compose state. */
val MainThreadHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

/** Invokes [block] on the Android main thread immediately. */
fun runOnMain(block: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
        block()
    } else {
        MainThreadHandler.post(block)
    }
}

/** Copies [text] to the system clipboard and triggers light haptic confirmation. */
@Composable
fun rememberCopyToClipboard(): (label: String, text: String) -> Unit {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    return remember(context, haptic) {
        { label, text ->
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(label, text))
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
}

/** Status indicator dot with subtle halo for HyperOS polish. */
@Composable
fun StatusDot(
    active: Boolean,
    modifier: Modifier = Modifier,
    activeColor: Color = DxColors.StatusGreen,
    inactiveColor: Color = DxColors.StatusRed,
    size: Dp = 10.dp,
) {
    val color = if (active) activeColor else inactiveColor
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size + 4.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = 0.18f)),
        )
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(color),
        )
    }
}

/** HyperOS squircle pill chip. */
@Composable
fun InfoChip(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MiuixTheme.colorScheme.secondaryContainer,
    contentColor: Color = MiuixTheme.colorScheme.onSurfaceSecondary,
    monospace: Boolean = false,
    compact: Boolean = false,
    leading: (@Composable (() -> Unit))? = null,
    trailing: (@Composable (() -> Unit))? = null,
) {
    val hPad = if (compact) 8.dp else 10.dp
    val vPad = if (compact) 3.dp else 5.dp
    Row(
        modifier = modifier
            .squircleBackground(color = containerColor, cornerRadius = 8.dp)
            .padding(horizontal = hPad, vertical = vPad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = text,
            color = contentColor,
            style = if (compact) MiuixTheme.textStyles.footnote2 else MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            fontFamily = if (monospace) FontFamily.Monospace else null,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailing != null) {
            Spacer(Modifier.width(4.dp))
            trailing()
        }
    }
}

/** Selectable HyperOS filter chip. */
@Composable
fun SelectableChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    activeColor: Color = MiuixTheme.colorScheme.primary,
    monospace: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val bg = if (selected) {
        activeColor
    } else {
        MiuixTheme.colorScheme.surfaceContainerHigh
    }
    val fg = if (selected) {
        Color.White
    } else {
        MiuixTheme.colorScheme.onSurfaceSecondary
    }
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .squircleBackground(color = bg, cornerRadius = 12.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                },
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = fg,
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            fontFamily = if (monospace) FontFamily.Monospace else null,
            maxLines = 1,
        )
    }
}

/** Multi-line wrapping flow layout for chips (zero external dependency). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipFlowRow(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = 8.dp,
    verticalSpacing: Dp = 8.dp,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        content = { content() },
    )
}

/** Consistent section header + squircle Card wrapper matching the MIUIX demo layout. */
@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    if (title != null) {
        EditorialSectionHeader(
            overline = "YUKI · 雪",
            title = title,
            modifier = modifier,
        )
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
        cornerRadius = CardDefaults.CornerRadius,
        insideMargin = insideMargin,
        content = content,
    )
}

/** Compact action button with automatic transient "Copied" confirmation state. */
@Composable
fun CopyTextButton(
    label: String,
    textToCopy: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = true,
) {
    val copyToClipboard = rememberCopyToClipboard()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1600L)
            copied = false
        }
    }
    Button(
        onClick = {
            copyToClipboard(label, textToCopy)
            copied = true
        },
        modifier = modifier,
        enabled = enabled && textToCopy.isNotEmpty(),
        cornerRadius = 12.dp,
        minWidth = if (compact) 0.dp else ButtonDefaults.MinWidth,
        minHeight = if (compact) 34.dp else ButtonDefaults.MinHeight,
        insideMargin = if (compact) PaddingValues(horizontal = 12.dp, vertical = 7.dp) else ButtonDefaults.InsideMargin,
        colors = if (copied) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
    ) {
        Icon(
            imageVector = if (copied) DxIcons.Check else DxIcons.Copy,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = if (copied) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryVariant,
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = if (copied) "Copied" else "Copy",
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = if (copied) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryVariant,
        )
    }
}

/** Inline feedback banner for results, warnings, and errors inside cards. */
@Composable
fun InlineBanner(
    text: String,
    isError: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val bg = if (isError) {
        MiuixTheme.colorScheme.errorContainer
    } else {
        MiuixTheme.colorScheme.surfaceContainerHigh
    }
    val fg = if (isError) {
        MiuixTheme.colorScheme.error
    } else {
        MiuixTheme.colorScheme.onSurfaceSecondary
    }
    val dotColor = if (isError) DxColors.ErrorRed else DxColors.StatusGreen
    Row(
        modifier = modifier
            .fillMaxWidth()
            .squircleBackground(color = bg, cornerRadius = 12.dp)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = fg,
        )
    }
}

/** Clean label/value row used inside HyperOS cards. */
@Composable
fun CardDetailRow(
    label: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    monospaceValue: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.main,
            color = MiuixTheme.colorScheme.onSurface,
        )
        if (trailing != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
                content = trailing,
            )
        } else if (value != null) {
            Text(
                text = value,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontFamily = if (monospaceValue) FontFamily.Monospace else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Monospace code block container with HyperOS squircle surface. */
@Composable
fun CodeBox(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    fontSizeSp: Float = 12f,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .squircleBackground(color = MiuixTheme.colorScheme.surfaceContainerHigh, cornerRadius = 12.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            fontFamily = FontFamily.Monospace,
            fontSize = fontSizeSp.sp,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Graceful empty / waiting placeholder inside cards — calm chibi mascot keeps it soft. */
@Composable
fun EmptyStateCard(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    showMascot: Boolean = true,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
        cornerRadius = CardDefaults.CornerRadius,
        insideMargin = PaddingValues(horizontal = 20.dp, vertical = 24.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (showMascot && !loading) {
                Image(
                    painter = painterResource(R.drawable.mascot_chibi),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(120.dp),
                )
                Spacer(Modifier.height(10.dp))
            }
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.5.dp,
                    size = 26.dp,
                )
                Spacer(Modifier.height(12.dp))
            }
            Text(
                text = title,
                style = MiuixTheme.textStyles.title4,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = description,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

/** Clean inline small spinner + text row. */
@Composable
fun InlineLoadingRow(
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            size = 18.dp,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/** Reusable semantic color spec for event types and hook actions. */
@Immutable
data class BadgeColorSpec(
    val accent: Color,
    val background: Color,
)

@Composable
fun eventTypeBadgeColors(type: String): BadgeColorSpec {
    val accent = when (type.lowercase()) {
        "hook_hit" -> DxColors.HookHitBlue
        "error" -> DxColors.ErrorRed
        "eval" -> DxColors.EvalPurple
        "log" -> DxColors.LogGreen
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    val bg = when (type.lowercase()) {
        "hook_hit" -> DxColors.HookHitBlue.copy(alpha = 0.15f)
        "error" -> DxColors.ErrorRed.copy(alpha = 0.15f)
        "eval" -> DxColors.EvalPurple.copy(alpha = 0.16f)
        "log" -> DxColors.LogGreen.copy(alpha = 0.15f)
        else -> MiuixTheme.colorScheme.secondaryContainer
    }
    return BadgeColorSpec(accent = accent, background = bg)
}

/**
 * Editorial section header: letterspaced overline + serif title + hairline rule.
 * The magazine-style replacement for plain SmallTitle headers.
 */
@Composable
fun EditorialSectionHeader(
    overline: String,
    title: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 10.dp, bottom = 8.dp),
    ) {
        Text(
            text = overline.uppercase(),
            style = MiuixTheme.textStyles.footnote2,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 2.sp,
            color = DxColors.BrandRedDeep,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = title,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Bold,
            fontSize = 22.sp,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        )
    }
}

/** Big serif numeral with a small caps label — magazine stat block. */
@Composable
fun EditorialStat(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    accent: Color = DxColors.BrandRedDeep,
) {
    Column(modifier = modifier) {
        Text(
            text = value,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Bold,
            fontSize = 26.sp,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label.uppercase(),
            style = MiuixTheme.textStyles.footnote2,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.4.sp,
            color = accent,
            maxLines = 1,
        )
    }
}
