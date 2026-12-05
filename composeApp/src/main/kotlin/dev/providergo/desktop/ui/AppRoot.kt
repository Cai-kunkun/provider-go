package dev.providergo.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import dev.providergo.core.AppInfo
import dev.providergo.core.settings.AppSettings
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.state.UiMessage
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.components.PillTone
import dev.providergo.desktop.ui.components.StatusPill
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

/**
 * The application shell.
 *
 * Replaces the old left-hand navigation rail with a horizontal tab strip in the
 * top bar. On a desktop window the rail cost ~90dp of width for six items and
 * left the content column to centre itself in the remainder; a tab strip returns
 * that width to the page and reads as one continuous bar with the title. The
 * content itself is capped at a comfortable measure rather than stretched to the
 * window, and page changes cross-fade instead of hard-switching.
 */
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
    // The start page can be overridden with PROVIDER_GO_START_PAGE. Synthetic
    // input does not reach Compose on this platform, so this is the only way to
    // open a specific page for a screenshot or an automated check.
    var selected by remember {
        mutableStateOf(
            System.getenv("PROVIDER_GO_START_PAGE")
                ?.trim()
                ?.let { name -> Destination.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } }
                ?: Destination.Overview,
        )
    }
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
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column {
                    // Title row: product identity on the left, live gateway
                    // state and the quit action on the right.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.Large, vertical = Spacing.Medium),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .width(10.dp)
                                    .height(10.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                            )
                            Spacer(Modifier.width(Spacing.Small))
                            Text(AppInfo.NAME, style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.width(Spacing.Small))
                            Text(
                                "v${AppInfo.VERSION}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        GatewayPill(gatewayState)
                        Spacer(Modifier.width(Spacing.Medium))
                        OutlinedButton(onClick = onQuit) { Text(s.quit) }
                    }

                    // Tab strip.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.Medium, vertical = Spacing.ExtraSmall),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.ExtraSmall),
                    ) {
                        Destination.entries.forEach { destination ->
                            NavTab(
                                label = labelFor(destination, s),
                                icon = destination.icon,
                                selected = selected == destination,
                                onClick = { selected = destination },
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            AnimatedContent(
                targetState = selected,
                transitionSpec = {
                    // A short cross-fade reads as continuity rather than a page
                    // swap; a slide would be louder than the content warrants.
                    fadeIn(spring(stiffness = Spring.StiffnessMediumLow)) togetherWith
                        fadeOut(spring(stiffness = Spring.StiffnessMediumLow))
                },
                label = "page",
            ) { destination ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.Large, vertical = Spacing.Large),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Column(
                            modifier = Modifier.widthIn(max = 1180.dp).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(Spacing.Large),
                        ) {
                            when (destination) {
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

private fun labelFor(destination: Destination, s: dev.providergo.desktop.i18n.Strings): String =
    when (destination) {
        Destination.Overview -> s.navOverview
        Destination.Providers -> s.navProviders
        Destination.FreeModels -> s.navFreeModels
        Destination.Routing -> s.navRouting
        Destination.Gateway -> s.navGateway
        Destination.Settings -> s.navSettings
    }

/**
 * One tab in the top strip.
 *
 * The selected tab gets a filled container; unselected ones stay transparent
 * until hovered. That is the Expressive pattern for a short, always-visible set
 * of destinations — a pill, not a full-width underline.
 */
@Composable
private fun NavTab(
    label: String,
    icon: AppIcon,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val container = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val content = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = container,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = Spacing.Medium, vertical = Spacing.Small),
        ) {
            AppIconGlyph(icon = icon, tint = content)
            Spacer(Modifier.width(Spacing.Small))
            Text(label, style = MaterialTheme.typography.labelLarge, color = content)
        }
    }
}

@Composable
private fun GatewayPill(gatewayState: GatewayState) {
    val s = strings
    val (label, tone) = when (gatewayState) {
        is GatewayState.Running -> format(s.chipRunning, "url" to gatewayState.info.baseUrl) to PillTone.OK
        GatewayState.Starting -> s.chipStarting to PillTone.WARN
        GatewayState.Stopping -> s.chipStopping to PillTone.WARN
        is GatewayState.Failed -> s.chipError to PillTone.ERROR
        GatewayState.Stopped -> s.chipStopped to PillTone.NEUTRAL
    }
    StatusPill(label, tone)
}

internal fun UiMessage.toDisplay(): String = text
