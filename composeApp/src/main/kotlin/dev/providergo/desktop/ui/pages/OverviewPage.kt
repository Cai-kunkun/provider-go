package dev.providergo.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.components.AppCard
import dev.providergo.desktop.ui.components.Hairline
import dev.providergo.desktop.ui.components.OutlinedPanel
import dev.providergo.desktop.ui.components.PageHeading
import dev.providergo.desktop.ui.components.PillTone
import dev.providergo.desktop.ui.components.StatTile
import dev.providergo.desktop.ui.components.StatusPill
import dev.providergo.gateway.supervisor.GatewayState

/**
 * The landing page.
 *
 * Restructured around what a user actually wants to know on opening the app:
 * is the gateway up, and what can it reach. Stats come first as a scannable
 * grid; the endpoint reference sits below as a compact list rather than a card
 * per route.
 */
@Composable
internal fun OverviewPage(state: AppState, gatewayState: GatewayState) {
    val s = strings
    val providers by state.providers.collectAsState()
    val mappings by state.mappings.collectAsState()
    val freeChannels by state.freeChannels.collectAsState()
    val freeReady = freeChannels.count { it.usableNow }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Large)) {
        PageHeading(title = s.overviewTitle, subtitle = s.overviewSubtitle)

        // Two rows of tiles: routing configuration, then the built-in free
        // channels. Four per row so the numbers stay comparable at a glance.
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Medium)) {
            StatTile(
                s.statProviders,
                providers.size.toString(),
                s.statProvidersCaption,
                Modifier.weight(1f),
            )
            StatTile(
                s.statActive,
                providers.count { it.provider.enabled }.toString(),
                s.statActiveCaption,
                Modifier.weight(1f),
            )
            StatTile(
                s.statKeys,
                providers.sumOf { it.keyCount }.toString(),
                s.statKeysCaption,
                Modifier.weight(1f),
            )
            StatTile(
                s.statMappings,
                mappings.size.toString(),
                s.statMappingsCaption,
                Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Medium)) {
            StatTile(
                s.statFreeChannels,
                freeChannels.size.toString(),
                s.statFreeChannelsCaption,
                Modifier.weight(1f),
            )
            // Accented: the one number that says "you can send a request right
            // now without configuring anything".
            StatTile(
                s.statFreeReady,
                freeReady.toString(),
                s.statFreeReadyCaption,
                Modifier.weight(1f),
                accent = true,
            )
        }

        GatewaySection(gatewayState)

        EndpointSection(gatewayState)
    }
}

@Composable
private fun GatewaySection(gatewayState: GatewayState) {
    val s = strings
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
        Text(s.sectionGateway, style = MaterialTheme.typography.titleMedium)
        AppCard(Modifier.fillMaxWidth()) {
            when (gatewayState) {
                is GatewayState.Running -> {
                    StatusPill(format(s.chipRunning, "url" to gatewayState.info.baseUrl), PillTone.OK)
                    Text(
                        gatewayState.info.baseUrl,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        format(s.gatewayPointAgents, "url" to gatewayState.info.baseUrl),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                GatewayState.Starting -> StatusPill(s.chipStarting, PillTone.WARN)
                GatewayState.Stopping -> StatusPill(s.chipStopping, PillTone.WARN)
                is GatewayState.Failed -> {
                    StatusPill(s.chipError, PillTone.ERROR)
                    Text(gatewayState.message, style = MaterialTheme.typography.bodySmall)
                }
                GatewayState.Stopped -> {
                    StatusPill(s.chipStopped, PillTone.NEUTRAL)
                    Text(
                        s.gatewayStoppedHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * The endpoint reference.
 *
 * One panel with a row per route, split by hairlines, instead of one card per
 * endpoint: the shape is a small table and a table reads faster than a stack of
 * equal-weight cards.
 */
@Composable
private fun EndpointSection(gatewayState: GatewayState) {
    val s = strings
    val base = (gatewayState as? GatewayState.Running)?.info?.baseUrl ?: "http://127.0.0.1:8787"
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
        Text(s.sectionEndpoint, style = MaterialTheme.typography.titleMedium)
        OutlinedPanel(Modifier.fillMaxWidth()) {
            EndpointRow("POST", "/v1/chat/completions", s.endpointDescription, base)
            Hairline()
            EndpointRow("POST", "/anthropic/v1/messages", s.endpointAnthropicMessages, base)
            Hairline()
            EndpointRow("GET", "/v1/models", s.endpointModels, base)
            Hairline()
            EndpointRow("GET", "/health", s.endpointHealth, base)
        }
    }
}

@Composable
private fun EndpointRow(method: String, path: String, description: String, baseUrl: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.Medium),
    ) {
        Text(
            method,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.width(48.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.ExtraSmall)) {
            Text(
                "$baseUrl$path",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
