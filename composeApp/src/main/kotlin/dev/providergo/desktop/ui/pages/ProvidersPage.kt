package dev.providergo.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.providergo.core.domain.Provider
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.state.UiMessage
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.components.ConfirmDialog
import dev.providergo.desktop.ui.components.EmptyState
import dev.providergo.desktop.ui.components.AppCard
import dev.providergo.desktop.ui.components.Hairline
import dev.providergo.desktop.ui.components.PageHeading
import dev.providergo.desktop.ui.components.PillTone
import dev.providergo.desktop.ui.components.StatusPill
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings

@Composable
internal fun ProvidersPage(state: AppState, scope: CoroutineScope) {
    val s = strings
    val providers by state.providers.collectAsState()
    var editing by remember { mutableStateOf<Provider?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Provider?>(null) }
    var managingKeys by remember { mutableStateOf<AppState.ProviderUi?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Large)) {
        PageHeading(
            title = s.providersTitle,
            subtitle = s.providersSubtitle,
        ) {
            Button(onClick = { creating = true }) { Text(s.addProvider) }
        }

        if (providers.isEmpty()) {
            EmptyState(
                title = s.noProvidersTitle,
                body = s.noProvidersBody,
            ) {
                Button(onClick = { creating = true }) { Text(s.addFirstProvider) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.Medium)) {
                providers.forEach { ui ->
                    ProviderCard(
                        ui = ui,
                        onEdit = { editing = ui.provider },
                        onManageKeys = { managingKeys = ui },
                        onDelete = { deleting = ui.provider },
                        onToggleEnabled = { enabled ->
                            scope.launch {
                                runCatching { state.setProviderEnabled(ui.provider.id, enabled) }
                                    .onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.failed)) }
                            }
                        },
                    )
                }
            }
        }
    }

    if (creating || editing != null) {
        ProviderEditorDialog(
            existing = editing,
            onDismiss = { creating = false; editing = null },
            onSave = { provider, apiKey ->
                scope.launch {
                    runCatching {
                        val isNew = state.providers.value.none { it.provider.id == provider.id }
                        state.saveProvider(provider)
                        if (apiKey.isNotBlank()) {
                            if (isNew) {
                                state.addKey(provider.id, label = provider.name, secret = apiKey, preferred = true)
                            } else {
                                // Editing: replace the preferred key's secret, or add one.
                                val preferred = state.providers.value
                                    .firstOrNull { it.provider.id == provider.id }
                                    ?.keys?.firstOrNull { it.preferred }
                                if (preferred != null) {
                                    state.updateKey(preferred.id, preferred.label, preferred.enabled, true, apiKey)
                                } else {
                                    state.addKey(provider.id, label = provider.name, secret = apiKey, preferred = true)
                                }
                            }
                        }
                    }
                        .onSuccess {
                            state.notify(UiMessage(UiMessage.Kind.INFO, format(s.savedProvider, "name" to provider.name)))
                            creating = false
                            editing = null
                        }
                        .onFailure {
                            state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.couldNotSaveProvider))
                        }
                }
            },
        )
    }

    deleting?.let { provider ->
        ConfirmDialog(
            title = format(s.deleteProviderTitle, "name" to provider.name),
            message = s.deleteProviderBody,
            onConfirm = {
                scope.launch {
                    runCatching { state.deleteProvider(provider.id) }
                        .onSuccess { state.notify(UiMessage(UiMessage.Kind.INFO, format(s.deletedProvider, "name" to provider.name))) }
                        .onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.deleteFailed)) }
                }
            },
            onDismiss = { deleting = null },
        )
    }

    managingKeys?.let { ui ->
        ApiKeysDialog(
            state = state,
            providerUi = ui,
            scope = scope,
            onDismiss = { managingKeys = null },
        )
    }
}

@Composable
private fun ProviderCard(
    ui: AppState.ProviderUi,
    onEdit: () -> Unit,
    onManageKeys: () -> Unit,
    onDelete: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
) {
    val s = strings
    AppCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(ui.provider.name, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(Spacing.Small))
                    // An enabled/disabled provider is the first thing a user
                    // scans for, so it gets a pill instead of relying on the
                    // switch position alone.
                    StatusPill(
                        if (ui.provider.enabled) s.freeBadgeReady else s.freeBadgeDisabled,
                        if (ui.provider.enabled) PillTone.OK else PillTone.NEUTRAL,
                    )
                }
                Text(
                    ui.provider.baseUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = ui.provider.enabled, onCheckedChange = onToggleEnabled)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Large)) {
            Meta(s.metaDefaultModel, ui.provider.defaultModel ?: "—")
            Meta(s.metaApiKeys, format(s.keysEnabled, "enabled" to ui.enabledKeyCount, "total" to ui.keyCount))
            Meta(s.metaHeaders, if (ui.provider.headers.isEmpty()) s.none else ui.provider.headers.size.toString())
        }
        Hairline()
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Small)) {
            TextButton(onClick = onManageKeys) { Text(s.apiKeys) }
            TextButton(onClick = onEdit) { Text(s.edit) }
            TextButton(onClick = onDelete) {
                Text(s.delete, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun Meta(label: String, value: String) {
    val s = strings
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun RowScopeSpacer() = Spacer(Modifier.width(Spacing.Small))

