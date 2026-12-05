package dev.providergo.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import dev.providergo.core.domain.ProviderKey
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.state.UiMessage
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.components.ConfirmDialog
import dev.providergo.desktop.ui.components.LabeledField
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings

@Composable
internal fun ApiKeysDialog(
    state: AppState,
    providerUi: AppState.ProviderUi,
    scope: CoroutineScope,
    onDismiss: () -> Unit,
) {
    val s = strings
    val providers by state.providers.collectAsState()
    // Re-read from the live list so edits are reflected immediately.
    val current = providers.firstOrNull { it.provider.id == providerUi.provider.id } ?: providerUi
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ProviderKey?>(null) }
    var editing by remember { mutableStateOf<ProviderKey?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(format(s.apiKeysTitle, "name" to current.provider.name)) },
        text = {
            Column(
                modifier = Modifier.width(600.dp).heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.Small),
            ) {
                if (!state.credentials.isSecure) {
                    Text(
                        format(s.credentialBackendInsecure, "backend" to state.credentials.backendName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    Text(
                        format(s.credentialBackendSecure, "backend" to state.credentials.backendName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (current.keys.isEmpty()) {
                    Text(s.noKeysYet)
                } else {
                    current.keys.forEach { key ->
                        KeyRow(
                            key = key,
                            onToggle = { enabled ->
                                scope.launch {
                                    runCatching { state.updateKey(key.id, key.label, enabled, key.preferred, null) }
                                        .onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.failed)) }
                                }
                            },
                            onPrefer = {
                                scope.launch { runCatching { state.setPreferredKey(current.provider.id, key.id) } }
                            },
                            onEdit = { editing = key },
                            onDelete = { deleting = key },
                        )
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { adding = true }) { Text(s.addKey) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s.close) } },
    )

    if (adding) {
        KeyEditorDialog(
            existing = null,
            onDismiss = { adding = false },
            onSave = { label, secret, preferred ->
                scope.launch {
                    runCatching { state.addKey(current.provider.id, label, secret, preferred) }
                        .onSuccess { state.notify(UiMessage(UiMessage.Kind.INFO, s.keyAdded)); adding = false }
                        .onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.couldNotAddKey)) }
                }
            },
        )
    }

    editing?.let { key ->
        KeyEditorDialog(
            existing = key,
            onDismiss = { editing = null },
            onSave = { label, secret, preferred ->
                scope.launch {
                    runCatching { state.updateKey(key.id, label, key.enabled, preferred, secret) }
                        .onSuccess { state.notify(UiMessage(UiMessage.Kind.INFO, s.keyUpdated)); editing = null }
                        .onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.couldNotUpdateKey)) }
                }
            },
        )
    }

    deleting?.let { key ->
        ConfirmDialog(
            title = s.deleteKeyTitle,
            message = format(s.deleteKeyBody, "label" to key.label),
            onConfirm = {
                scope.launch {
                    runCatching { state.deleteKey(key.id) }
                        .onSuccess { state.notify(UiMessage(UiMessage.Kind.INFO, s.keyDeleted)) }
                        .onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.deleteFailed)) }
                }
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun KeyRow(
    key: ProviderKey,
    onToggle: (Boolean) -> Unit,
    onPrefer: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val s = strings
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.ExtraSmall), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(key.label, style = MaterialTheme.typography.titleSmall)
                if (key.preferred) {
                    Text(
                        s.preferred,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(key.masked, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onPrefer, enabled = !key.preferred) { Text(s.prefer) }
        TextButton(onClick = onEdit) { Text(s.edit) }
        Switch(checked = key.enabled, onCheckedChange = onToggle)
        TextButton(onClick = onDelete) { Text(s.delete, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun KeyEditorDialog(
    existing: ProviderKey?,
    onDismiss: () -> Unit,
    onSave: (label: String, secret: String, preferred: Boolean) -> Unit,
) {
    val s = strings
    var label by remember { mutableStateOf(existing?.label.orEmpty()) }
    var secret by remember { mutableStateOf("") }
    var preferred by remember { mutableStateOf(existing?.preferred ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) s.addKeyTitle else s.editKeyTitle) },
        text = {
            Column(modifier = Modifier.width(460.dp), verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                LabeledField(s.fieldKeyLabel, label, { label = it }, isError = label.isBlank())
                LabeledField(
                    if (existing == null) s.fieldApiKey else s.fieldApiKeyKeep,
                    secret,
                    { secret = it },
                    supportingText = s.fieldApiKeyHint,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = preferred, onCheckedChange = { preferred = it })
                    androidx.compose.foundation.layout.Spacer(Modifier.width(Spacing.Small))
                    Text(s.useAsPreferred, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = label.isNotBlank() && (existing != null || secret.isNotBlank()),
                onClick = { onSave(label, secret, preferred) },
            ) { Text(s.save) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s.cancel) } },
    )
}
