package io.github.reverserid.ami.app.ui.components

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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.reverserid.ami.R
import io.github.reverserid.ami.app.ui.DxColors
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

/** Shared main-thread Handler for posting background callbacks back into Compose state. */
val MainThreadHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

fun runOnMain(block: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
        block()
    } else {
        MainThreadHandler.post(block)
    }
}

@Composable
fun rememberCopyToClipboard(): (label: String, text: String) -> Unit {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    return remember(context, haptic) {
        { label, text ->
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText(label, text)
            clipboard?.setPrimaryClip(clip)
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }
}

@Composable
fun StatusDot(
    active: Boolean = true,
    modifier: Modifier = Modifier,
    size: Dp = 9.dp,
    activeColor: Color = DxColors.StatusGreen,
    inactiveColor: Color = DxColors.StatusRed,
) {
    val color = if (active) activeColor else inactiveColor
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
fun InfoChip(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    monospace: Boolean = false,
    fontWeight: FontWeight = FontWeight.Medium,
) {
    val hPad = if (compact) 8.dp else 10.dp
    val vPad = if (compact) 3.dp else 5.dp
    val radius = if (compact) 10.dp else 12.dp
    val fontSize = if (compact) 10.sp else 11.sp
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(radius))
            .background(containerColor)
            .padding(horizontal = hPad, vertical = vPad),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontSize = fontSize,
                fontWeight = fontWeight,
                letterSpacing = 0.4.sp,
            ),
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            color = contentColor,
            maxLines = 1,
        )
    }
}

@Composable
fun SelectableChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeColor: Color = DxColors.BrandRed,
    monospace: Boolean = false,
) {
    val bg = when {
        !enabled -> MiuixTheme.colorScheme.surfaceContainer
        selected -> activeColor
        else -> MiuixTheme.colorScheme.surfaceContainerHigh
    }
    val fg = when {
        !enabled -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        selected -> Color.White
        else -> MiuixTheme.colorScheme.onSurface
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.body2,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            color = fg,
            maxLines = 1,
        )
    }
}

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
    ) { content() }
}

/**
 * White card surface. When [title] is supplied the card is preceded by a modern calm header
 * (small-caps muted label + clean sans title).
 */
@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    if (title != null) {
        SimpleSectionHeader(
            title = title,
            modifier = modifier,
        )
    }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
        cornerRadius = 22.dp,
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
        insideMargin = if (compact) {
            PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        } else {
            PaddingValues(horizontal = 16.dp, vertical = 10.dp)
        },
    ) {
        Icon(
            imageVector = if (copied) DxIcons.Check else DxIcons.Copy,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = if (copied) "Copied" else label,
            style = MiuixTheme.textStyles.button,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

/** Inline banner used for transient feedback inside a card body. */
@Composable
fun InlineBanner(
    text: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
) {
    val container = if (isError) DxColors.ErrorRed.copy(alpha = 0.12f) else DxColors.SoftSage.copy(alpha = 0.18f)
    val content = if (isError) DxColors.ErrorRed else DxColors.SoftSage
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(
            active = !isError,
            size = 8.dp,
            activeColor = content,
            inactiveColor = content,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
        )
    }
}

/**
 * Key/value row. Supports a simple string value (legacy, also monospace flag) or a fully
 * custom [trailing] composable on the right side.
 */
@Composable
fun CardDetailRow(
    label: String,
    value: String? = null,
    modifier: Modifier = Modifier,
    monospaceValue: Boolean = false,
    valueColor: Color = MiuixTheme.colorScheme.onSurface,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.width(12.dp))
        if (trailing != null) {
            trailing()
        } else if (value != null) {
            Text(
                text = value,
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.Medium,
                fontFamily = if (monospaceValue) FontFamily.Monospace else FontFamily.Default,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Monospace code / command box. */
@Composable
fun CodeBox(
    text: String,
    modifier: Modifier = Modifier,
    fontSizeSp: Float = 13f,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = fontSizeSp.sp),
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurface,
        )
    }
}

/** Empty-state card with icon and message. */
@Composable
fun EmptyStateCard(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    illustrationRes: Int? = null,
    loading: Boolean = false,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        cornerRadius = 22.dp,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 28.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 2.5.dp,
                    size = 28.dp,
                )
                Spacer(Modifier.height(14.dp))
            } else if (illustrationRes != null) {
                Image(
                    painter = painterResource(illustrationRes),
                    contentDescription = null,
                    modifier = Modifier.size(84.dp),
                )
                Spacer(Modifier.height(10.dp))
            }
            Text(
                text = title,
                style = MiuixTheme.textStyles.title3,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = description,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun InlineLoadingRow(
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            strokeWidth = 2.dp,
            size = 16.dp,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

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
 * Modern calm section header: small-caps muted label + clean sans title.
 * Signature intentionally mirrors the earlier editorial name so callers don't churn.
 */
@Composable
fun EditorialSectionHeader(
    overline: String,
    title: String,
    modifier: Modifier = Modifier,
) {
    ModernSectionHeader(
        label = overline,
        title = title,
        modifier = modifier,
    )
}

/**
 * Modern calm header. Small uppercase muted label above a clean sans title in onSurface ink.
 */
@Composable
fun ModernSectionHeader(
    label: String,
    title: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 20.dp, bottom = 10.dp),
    ) {
        Text(
            text = label.uppercase(),
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.4.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = title,
            style = MiuixTheme.textStyles.title3,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            color = MiuixTheme.colorScheme.onSurface,
        )
    }
}

/**
 * Clean section header: just the title, no overline. Used by [SectionCard] so the same visual
 * doesn't repeat on every card.
 */
@Composable
fun SimpleSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 20.dp, bottom = 10.dp),
    ) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.title3,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            color = MiuixTheme.colorScheme.onSurface,
        )
    }
}

/** Simple stat block — bold sans numeral + muted small-caps label. */
@Composable
fun EditorialStat(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    accent: Color = DxColors.SoftSage,
) {
    Column(modifier = modifier) {
        Text(
            text = value,
            fontWeight = FontWeight.Bold,
            fontSize = 22.sp,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label.uppercase(),
            style = MiuixTheme.textStyles.footnote2,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.2.sp,
            color = accent,
            maxLines = 1,
        )
    }
}

/**
 * Square tile with a leading circular icon badge, title and caption. Used in the Status page
 * "Quick actions" grid; single tap fires [onClick].
 */
@Composable
fun QuickActionTile(
    icon: ImageVector,
    label: String,
    caption: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = DxColors.SoftSage,
    enabled: Boolean = true,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick),
        cornerRadius = 20.dp,
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = accent,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = label,
                style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = caption,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
