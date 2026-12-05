package dev.providergo.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.providergo.core.AppInfo
import dev.providergo.core.settings.AppSettings
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.state.UiMessage
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.pages.FreeModelsPage
import dev.providergo.desktop.ui.pages.GatewayPage
import dev.providergo.desktop.ui.pages.OverviewPage
import dev.providergo.desktop.ui.pages.ProvidersPage
import dev.providergo.desktop.ui.pages.RoutingPage
import dev.providergo.desktop.ui.pages.SettingsPage
import dev.providergo.gateway.supervisor.GatewayState
import dev.providergo.gateway.supervisor.GatewaySupervisor
import kotlinx.coroutines.launch

/** Top-level navigation destinations. */
internal enum class Destination(val icon: AppIcon) {
    Overview(AppIcon.Overview),
    Providers(AppIcon.Providers),
    FreeModels(AppIcon.FreeModels),
    Routing(AppIcon.Routing),
    Gateway(AppIcon.Gateway),
    Settings(AppIcon.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppRoot(
    state: AppState,
    supervisor: GatewaySupervisor,
    gatewayState: GatewayState,
    settings: AppSettings,
    isDarkTheme: Boolean,
    onSettingsChange: (AppSettings) -> Unit,
    onQuit: () -> Unit,
) {
    val s = strings
    var selected by remember { mutableStateOf(Destination.Overview) }
    val snackbar = remember { SnackbarHostState() }
    val message by state.message.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it.text)
            state.clearMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(AppInfo.NAME, style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.width(Spacing.Small))
                        Text(
                            "v${AppInfo.VERSION}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    GatewayChip(gatewayState)
                    Spacer(Modifier.width(Spacing.Medium))
                    OutlinedButton(onClick = onQuit) { Text(s.quit) }
                    Spacer(Modifier.width(Spacing.Medium))
                },
            )
        },
    ) { padding ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            NavigationRail(modifier = Modifier.fillMaxHeight()) {
                Spacer(Modifier.height(Spacing.Small))
                Destination.entries.forEach { destination ->
                    val active = selected == destination
                    NavigationRailItem(
                        selected = active,
                        onClick = { selected = destination },
                        icon = {
                            AppIconGlyph(
                                icon = destination.icon,
                                tint = if (active) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        label = {
                            Text(
                                when (destination) {
                                    Destination.Overview -> s.navOverview
                                    Destination.Providers -> s.navProviders
                                    Destination.FreeModels -> s.navFreeModels
                                    Destination.Routing -> s.navRouting
                                    Destination.Gateway -> s.navGateway
                                    Destination.Settings -> s.navSettings
                                },
                            )
                        },
                    )
                }
            }

            VerticalDivider(modifier = Modifier.fillMaxHeight())

            Box(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.Large, vertical = Spacing.Medium),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(0.92f),
                            verticalArrangement = Arrangement.spacedBy(Spacing.Medium),
                        ) {
                            when (selected) {
                                Destination.Overview -> OverviewPage(state, gatewayState)
                                Destination.Providers -> ProvidersPage(state, scope)
                                Destination.FreeModels -> FreeModelsPage(state, scope)
                                Destination.Routing -> RoutingPage(state, scope)
                                Destination.Gateway -> GatewayPage(
                                    state = state,
                                    supervisor = supervisor,
                                    gatewayState = gatewayState,
                                    onSettingsChange = onSettingsChange,
                                )
                                Destination.Settings -> SettingsPage(
                                    state = state,
                                    settings = settings,
                                    isDarkTheme = isDarkTheme,
                                    onSettingsChange = onSettingsChange,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GatewayChip(gatewayState: GatewayState) {
    val s = strings
    val (label, color) = when (gatewayState) {
        is GatewayState.Running ->
            format(s.chipRunning, "url" to gatewayState.info.baseUrl) to MaterialTheme.colorScheme.primary
        GatewayState.Starting -> s.chipStarting to MaterialTheme.colorScheme.tertiary
        GatewayState.Stopping -> s.chipStopping to MaterialTheme.colorScheme.tertiary
        is GatewayState.Failed -> s.chipError to MaterialTheme.colorScheme.error
        GatewayState.Stopped -> s.chipStopped to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(label, style = MaterialTheme.typography.labelMedium, color = color)
}

internal fun UiMessage.toDisplay(): String = text
