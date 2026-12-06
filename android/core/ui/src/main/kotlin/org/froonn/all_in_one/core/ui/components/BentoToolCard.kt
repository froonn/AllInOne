package org.froonn.all_in_one.core.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.froonn.all_in_one.core.model.HubCardSummary
import org.froonn.all_in_one.core.model.QuickActionKind
import org.froonn.all_in_one.core.model.StatusTone
import org.froonn.all_in_one.core.model.UiText
import org.froonn.all_in_one.core.ui.text.asString
import org.froonn.all_in_one.core.ui.theme.AllInOneThemeTokens
import org.froonn.all_in_one.core.ui.theme.AppMotion
import org.froonn.all_in_one.core.ui.theme.tabular

@Composable
fun BentoToolCard(
    title: UiText,
    icon: ImageVector,
    summary: HubCardSummary,
    onClick: () -> Unit,
    onQuickAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusPair = AllInOneThemeTokens.statusColors.forTone(summary.status)
    val haptic = LocalHapticFeedback.current
    val headlineText = summary.headline.asString()
    val subtitleText = summary.subtitle?.asString()

    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(statusPair.container),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = statusPair.content,
                        modifier = Modifier.size(22.dp),
                    )
                }

                val quickAction = summary.quickAction
                if (quickAction != null) {
                    FilledTonalIconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                            onQuickAction()
                        },
                        modifier = Modifier.size(34.dp),
                    ) {
                        if (quickAction.isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = quickAction.kind.toIcon(),
                                contentDescription = quickAction.contentDescription.asString(),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else if (summary.status != StatusTone.NEUTRAL) {
                    Box(
                        modifier = Modifier
                            .padding(top = 4.dp, end = 2.dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusPair.content),
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = title.asString(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(modifier = Modifier.height(4.dp))

            if (AppMotion.ENABLE_TRANSITIONS) {
                AnimatedContent(
                    targetState = headlineText,
                    label = "tool_headline",
                ) { headline ->
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleLarge.tabular(),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Text(
                    text = headlineText,
                    style = MaterialTheme.typography.titleLarge.tabular(),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!subtitleText.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun QuickActionKind.toIcon(): ImageVector = when (this) {
    QuickActionKind.REFRESH -> Icons.Rounded.Refresh
    QuickActionKind.TOGGLE_ON, QuickActionKind.TOGGLE_OFF -> Icons.Rounded.PowerSettingsNew
    QuickActionKind.SEND -> Icons.AutoMirrored.Rounded.Send
    QuickActionKind.OPEN -> Icons.AutoMirrored.Rounded.OpenInNew
}
