package dev.providergo.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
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
import dev.providergo.core.domain.ModelMapping
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.state.UiMessage
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.components.EmptyState
import dev.providergo.desktop.ui.components.LabeledField
import dev.providergo.desktop.ui.components.PageHeading
import dev.providergo.desktop.ui.components.Section
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings

@Composable
internal fun RoutingPage(state: AppState, scope: CoroutineScope) {
    val s = strings
    val providers by state.providers.collectAsState()
    val routes by state.routes.collectAsState()
    val mappings by state.mappings.collectAsState()
    var addingMapping by remember { mutableStateOf(false) }
    var editingMapping by remember { mutableStateOf<ModelMapping?>(null) }

    val ordered = routes.sortedBy { it.position }
    val routeList = ordered.mapNotNull { entry -> providers.firstOrNull { it.provider.id == entry.providerId } }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Large)) {
        PageHeading(
            title = s.routingTitle,
            subtitle = s.routingSubtitle,
        )

        Section(s.failoverOrder) {
            if (routeList.isEmpty()) {
                EmptyState(
                    title = s.noFailoverTitle,
                    body = s.noFailoverBody,
                )
            } else {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(Spacing.Medium), verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                        Text(
                            s.failoverOrderHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        routeList.forEachIndexed { index, ui ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${index + 1}.",
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.width(32.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ui.provider.name, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        if (index == 0) s.primary else format(s.fallback, "index" to index),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(
                                    enabled = index > 0,
                                    onClick = {
                                        val ids = routeList.map { it.provider.id }.toMutableList()
                                        ids.add(index - 1, ids.removeAt(index))
                                        scope.launch { runCatching { state.reorderRoutes(ids) } }
                                    },
                                ) { Text(s.moveUp) }
                                TextButton(
                                    enabled = index < routeList.lastIndex,
                                    onClick = {
                                        val ids = routeList.map { it.provider.id }.toMutableList()
                                        ids.add(index + 1, ids.removeAt(index))
                                        scope.launch { runCatching { state.reorderRoutes(ids) } }
                                    },
                                ) { Text(s.moveDown) }
                            }
                        }
                    }
                }
            }
        }

        Section(s.modelMappings) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    s.modelMappingsHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { addingMapping = true }) { Text(s.addMapping) }
            }
            if (mappings.isEmpty()) {
                EmptyState(
                    title = s.noMappingsTitle,
                    body = s.noMappingsBody,
                )
            } else {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(Spacing.Medium), verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                        mappings.forEach { mapping ->
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${mapping.sourceModel}  →  ${mapping.targetModel}",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                if (!mapping.enabled) {
                                    Text(
                                        s.disabled,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                TextButton(onClick = { editingMapping = mapping }) { Text(s.edit) }
                                TextButton(onClick = {
                                    scope.launch { runCatching { state.deleteMapping(mapping.sourceModel) } }
                                }) { Text(s.delete, color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
        }
    }

    if (addingMapping || editingMapping != null) {
        MappingDialog(
            existing = editingMapping,
            onDismiss = { addingMapping = false; editingMapping = null },
            onSave = { mapping ->
                scope.launch {
                    runCatching { state.saveMapping(mapping) }
                        .onSuccess {
                            state.notify(UiMessage(UiMessage.Kind.INFO, s.mappingSaved))
                            addingMapping = false
                            editingMapping = null
                        }
                        .onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.couldNotSaveProvider)) }
                }
            },
        )
    }
}

@Composable
private fun MappingDialog(
    existing: ModelMapping?,
    onDismiss: () -> Unit,
    onSave: (ModelMapping) -> Unit,
) {
    val s = strings
    var source by remember { mutableStateOf(existing?.sourceModel.orEmpty()) }
    var target by remember { mutableStateOf(existing?.targetModel.orEmpty()) }
    var enabled by remember { mutableStateOf(existing?.enabled ?: true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) s.addMappingTitle else s.editMappingTitle) },
        text = {
            Column(modifier = Modifier.width(460.dp), verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                LabeledField(
                    s.fieldAgentModel,
                    source,
                    { source = it },
                    isError = source.isBlank(),
                    supportingText = s.fieldAgentModelHint,
                )
                LabeledField(
                    s.fieldUpstreamModel,
                    target,
                    { target = it },
                    isError = target.isBlank(),
                    supportingText = s.fieldUpstreamModelHint,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Switch(checked = enabled, onCheckedChange = { enabled = it })
                    androidx.compose.foundation.layout.Spacer(Modifier.width(Spacing.Small))
                    Text(s.fieldEnabled)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = source.isNotBlank() && target.isNotBlank(),
                onClick = { onSave(ModelMapping(source.trim(), target.trim(), enabled)) },
            ) { Text(s.save) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s.cancel) } },
    )
}
