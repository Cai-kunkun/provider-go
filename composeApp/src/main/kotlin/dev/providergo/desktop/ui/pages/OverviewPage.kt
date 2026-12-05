package dev.providergo.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.components.PageHeader
import dev.providergo.desktop.ui.components.Section
import dev.providergo.desktop.ui.components.StatusLine
import dev.providergo.gateway.supervisor.GatewayState
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings

@Composable
internal fun OverviewPage(state: AppState, gatewayState: GatewayState) {
    val s = strings
    val providers by state.providers.collectAsState()
    val mappings by state.mappings.collectAsState()
    // Free channels are part of what this app can reach, so leaving them out of
    // the overview made nine built-in channels look like they did not exist.
    // Only the channels that are enabled and usable without a login are
    // counted as "usable now"; a login-only channel still needs the user.
    val freeChannels by state.freeChannels.collectAsState()
    val freeReady = freeChannels.count { it.usableNow }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Large)) {
        PageHeader(
            title = s.overviewTitle,
            subtitle = s.overviewSubtitle,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Medium)) {
            StatCard(s.statProviders, providers.size.toString(), s.statProvidersCaption, Modifier.weight(1f))
            StatCard(s.statActive, providers.count { it.provider.enabled }.toString(), s.statActiveCaption, Modifier.weight(1f))
            StatCard(s.statKeys, providers.sumOf { it.keyCount }.toString(), s.statKeysCaption, Modifier.weight(1f))
            StatCard(s.statMappings, mappings.size.toString(), s.statMappingsCaption, Modifier.weight(1f))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Medium)) {
            StatCard(s.statFreeChannels, freeChannels.size.toString(), s.statFreeChannelsCaption, Modifier.weight(1f))
            StatCard(s.statFreeReady, freeReady.toString(), s.statFreeReadyCaption, Modifier.weight(1f))
        }

        Section(s.sectionGateway) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.Medium),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Small),
                ) {
                    when (gatewayState) {
                        is GatewayState.Running -> {
                            StatusLine(format(s.gatewayRunningAt, "url" to gatewayState.info.baseUrl), ok = true)
                            Text(
                                format(s.gatewayPointAgents, "url" to gatewayState.info.baseUrl),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GatewayState.Starting -> StatusLine(s.gatewayStarting, ok = false)
                        GatewayState.Stopping -> StatusLine(s.gatewayStopping, ok = false)
                        is GatewayState.Failed -> StatusLine(gatewayState.message, ok = false)
                        GatewayState.Stopped -> StatusLine(s.gatewayStoppedHint, ok = false)
                    }
                }
            }
        }

        Section(s.sectionEndpoint) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.Medium),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Small),
                ) {
                    // Both front doors are listed: an OpenAI client and an
                    // Anthropic SDK take different paths, and the overview is
                    // where a user looks first.
                    Text("POST /v1/chat/completions", style = MaterialTheme.typography.titleSmall)
                    Text(
                        s.endpointDescription,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("POST /anthropic/v1/messages", style = MaterialTheme.typography.titleSmall)
                    Text(
                        s.endpointAnthropicMessages,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        s.endpointAnthropicHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatCard(label: String, value: String, caption: String, modifier: Modifier = Modifier) {
    val s = strings
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier.padding(Spacing.Medium),
            verticalArrangement = Arrangement.spacedBy(Spacing.ExtraSmall),
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.headlineMedium)
            Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
