package org.froonn.all_in_one.hub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.froonn.all_in_one.R
import org.froonn.all_in_one.core.model.FeatureId
import org.froonn.all_in_one.core.model.HubCardSize
import org.froonn.all_in_one.core.ui.components.AllInOneScaffold
import org.froonn.all_in_one.core.ui.components.BentoToolCard
import org.froonn.all_in_one.core.ui.components.LiveBridgeHeroBanner
import org.froonn.all_in_one.core.ui.components.SectionCard
import org.froonn.all_in_one.core.ui.components.SectionHeader

@Composable
fun HubScreen(
    viewModel: HubViewModel,
    onOpenSettings: () -> Unit,
    onOpenBridge: () -> Unit,
    onOpenTool: (FeatureId) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    AllInOneScaffold(
        title = stringResource(R.string.app_name),
        actions = {
            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.hub_settings_cd),
                )
            }
        },
    ) { innerPadding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(2) }) {
                LiveBridgeHeroBanner(
                    model = state.bridgeBanner,
                    onBannerClick = onOpenBridge,
                    onActionClick = viewModel::onToggleBridge,
                )
            }

            if (state.tools.isEmpty()) {
                item(span = { GridItemSpan(2) }) {
                    EmptyHubCard(onOpenSettings = onOpenSettings)
                }
            } else {
                item(span = { GridItemSpan(2) }) {
                    SectionHeader(title = stringResource(R.string.hub_section_tools))
                }

                items(
                    items = state.tools,
                    key = { it.metadata.id.value },
                    span = { item ->
                        GridItemSpan(
                            if (item.metadata.cardSize == HubCardSize.WIDE) 2 else 1,
                        )
                    },
                ) { item ->
                    BentoToolCard(
                        title = item.metadata.title,
                        icon = item.icon,
                        summary = item.summary,
                        onClick = { onOpenTool(item.metadata.id) },
                        onQuickAction = { viewModel.onToolQuickAction(item.metadata.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyHubCard(onOpenSettings: () -> Unit) {
    SectionCard(modifier = Modifier.padding(top = 4.dp)) {
        Column(modifier = Modifier.padding(20.dp)) {
            Icon(
                imageVector = Icons.Rounded.Extension,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.hub_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.hub_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(16.dp))
            FilledTonalButton(
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.hub_empty_action))
            }
        }
    }
}
