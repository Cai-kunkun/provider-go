package dev.providergo.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.providergo.core.settings.AppSettings
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.state.UiMessage
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.components.LabeledField
import dev.providergo.desktop.ui.components.PageHeader
import dev.providergo.desktop.ui.components.Section
import dev.providergo.desktop.ui.components.StatusLine
import dev.providergo.gateway.supervisor.GatewayState
import dev.providergo.gateway.supervisor.GatewaySupervisor
import kotlinx.coroutines.launch
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings

@Composable
internal fun GatewayPage(
    state: AppState,
    supervisor: GatewaySupervisor,
    gatewayState: GatewayState,
    onSettingsChange: (AppSettings) -> Unit,
) {
    val s = strings
    val settings by state.settings.collectAsState()
    val scope = rememberCoroutineScope()

    fun start() = scope.launch {
        runCatching {
            supervisor.start(settings.gatewayHost, settings.gatewayPort, state.paths.dataDir)
        }.onFailure {
            state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.gatewayStartFailed))
        }
    }

    fun stop() = scope.launch {
        runCatching { supervisor.stop(force = false) }
            .onSuccess { state.notify(UiMessage(UiMessage.Kind.INFO, s.gatewayStoppedToast)) }
    }

    fun restart() = scope.launch {
        runCatching {
            supervisor.restart(settings.gatewayHost, settings.gatewayPort, state.paths.dataDir)
        }.onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.gatewayRestartFailed)) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Large)) {
        PageHeader(
            title = s.gatewayTitle,
            subtitle = s.gatewaySubtitle,
        )
        Text(
            s.quitKeepsGatewayRunning,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(Spacing.Medium), verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                when (gatewayState) {
                    is GatewayState.Running -> {
                        StatusLine(s.gatewayRuntime, ok = true)
                        Text(format(s.gatewayBaseUrl, "url" to gatewayState.info.baseUrl), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (gatewayState.owned) s.gatewayManagedByApp else s.gatewayAdopted,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    GatewayState.Starting -> StatusLine(s.gatewayStarting, ok = false)
                    GatewayState.Stopping -> StatusLine(s.gatewayStopping, ok = false)
                    is GatewayState.Failed -> StatusLine(format(s.gatewayFailedPrefix, "message" to gatewayState.message), ok = false)
                    GatewayState.Stopped -> StatusLine(s.chipStopped, ok = false)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                    val running = gatewayState is GatewayState.Running
                    Button(onClick = ::start, enabled = !running) { Text(s.start) }
                    OutlinedButton(onClick = ::stop, enabled = running) { Text(s.stop) }
                    OutlinedButton(onClick = ::restart) { Text(s.restart) }
                }
            }
        }

        // The endpoint list is the part a user actually copies out of this page.
        // It lists every route rather than only the OpenAI one, because an
        // Anthropic SDK, a models probe and a plain chat client each need a
        // different URL and none of them is discoverable otherwise.
        if (gatewayState is GatewayState.Running) {
            EndpointList(
                baseUrl = gatewayState.info.baseUrl,
                authRequired = !isLoopbackHost(settings.gatewayHost),
            )
        }

        Section(s.listenAddress) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Medium)) {
                LabeledField(
                    s.fieldHost,
                    settings.gatewayHost,
                    { onSettingsChange(settings.copy(gatewayHost = it)) },
                    modifier = Modifier.weight(1f),
                    supportingText = s.fieldHostHint,
                )
                LabeledField(
                    s.fieldPort,
                    settings.gatewayPort.toString(),
                    { text -> text.toIntOrNull()?.let { onSettingsChange(settings.copy(gatewayPort = it)) } },
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                s.changesApplyOnRestart,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Mirrors the gateway's own rule: anything but loopback needs a token. */
private fun isLoopbackHost(host: String): Boolean {
    val normalized = host.trim().lowercase()
    return normalized == "localhost" ||
        normalized == "::1" ||
        normalized == "0:0:0:0:0:0:0:1" ||
        normalized.startsWith("127.")
}

/**
 * Every route the gateway serves, with a copy button.
 *
 * Paths are shown in full rather than as a base URL plus a note, because the
 * two front doors take different suffixes (`/v1` and `/anthropic`) and a user
 * pasting the wrong one gets a 404 with no hint about which one was meant.
 */
@Composable
private fun EndpointList(baseUrl: String, authRequired: Boolean) {
    val s = strings
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val copiedPath = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<String?>(null)
    }

    Section(s.endpointsTitle) {
        Text(
            s.endpointsSubtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (authRequired) {
            Text(
                s.endpointsAuthRequired,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(Spacing.Medium),
                verticalArrangement = Arrangement.spacedBy(Spacing.Medium),
            ) {
                EndpointRow(
                    label = s.endpointChatCompletions,
                    path = "/v1/chat/completions",
                    baseUrl = baseUrl,
                    copied = copiedPath.value == "/v1/chat/completions",
                    onCopy = {
                        clipboard.setText(
                            androidx.compose.ui.text.AnnotatedString("$baseUrl/v1/chat/completions"),
                        )
                        copiedPath.value = "/v1/chat/completions"
                    },
                )
                EndpointRow(
                    label = s.endpointModels,
                    path = "/v1/models",
                    baseUrl = baseUrl,
                    copied = copiedPath.value == "/v1/models",
                    onCopy = {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString("$baseUrl/v1/models"))
                        copiedPath.value = "/v1/models"
                    },
                )
                EndpointRow(
                    label = s.endpointAnthropicMessages,
                    path = "/anthropic/v1/messages",
                    baseUrl = baseUrl,
                    copied = copiedPath.value == "/anthropic/v1/messages",
                    onCopy = {
                        clipboard.setText(
                            androidx.compose.ui.text.AnnotatedString("$baseUrl/anthropic"),
                        )
                        copiedPath.value = "/anthropic/v1/messages"
                    },
                    detail = s.endpointAnthropicHint,
                )
                EndpointRow(
                    label = s.endpointHealth,
                    path = "/health",
                    baseUrl = baseUrl,
                    copied = copiedPath.value == "/health",
                    onCopy = {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString("$baseUrl/health"))
                        copiedPath.value = "/health"
                    },
                )
            }
        }
    }
}

/** One route: its purpose, its full URL, and a copy button. */
@Composable
private fun EndpointRow(
    label: String,
    path: String,
    baseUrl: String,
    copied: Boolean,
    onCopy: () -> Unit,
    detail: String? = null,
) {
    val s = strings
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.ExtraSmall)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.Small),
        ) {
            Text(
                "$baseUrl$path",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = onCopy) {
                Text(if (copied) s.endpointCopied else s.endpointCopy)
            }
        }
        detail?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
