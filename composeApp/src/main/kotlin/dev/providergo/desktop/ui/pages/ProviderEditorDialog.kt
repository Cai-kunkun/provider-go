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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.providergo.core.domain.Provider
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.components.LabeledField
import java.util.UUID
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings

@Composable
internal fun ProviderEditorDialog(
    existing: Provider?,
    onDismiss: () -> Unit,
    onSave: (Provider, String) -> Unit,
) {
    val s = strings
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var baseUrl by remember { mutableStateOf(existing?.baseUrl.orEmpty()) }
    var defaultModel by remember { mutableStateOf(existing?.defaultModel.orEmpty()) }
    var headersText by remember {
        mutableStateOf(existing?.headers?.entries?.joinToString("\n") { "${it.key}: ${it.value}" }.orEmpty())
    }
    var enabled by remember { mutableStateOf(existing?.enabled ?: true) }
    var error by remember { mutableStateOf<String?>(null) }
    var keySecret by remember { mutableStateOf("") }

    val candidate = Provider(
        id = existing?.id ?: UUID.randomUUID().toString(),
        name = name,
        baseUrl = baseUrl,
        defaultModel = defaultModel.takeIf { it.isNotBlank() },
        headers = parseHeaders(headersText),
        enabled = enabled,
        createdAt = existing?.createdAt ?: 0L,
        updatedAt = existing?.updatedAt ?: 0L,
    )
    val problems = candidate.validate()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) s.addProviderTitle else s.editProviderTitle) },
        text = {
            Column(
                modifier = Modifier
                    .width(520.dp)
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.Small),
            ) {
                LabeledField(s.fieldName, name, { name = it }, isError = name.isBlank())
                LabeledField(
                    s.fieldBaseUrl,
                    baseUrl,
                    { baseUrl = it },
                    placeholder = s.fieldBaseUrlPlaceholder,
                    supportingText = s.fieldBaseUrlHint,
                )
                LabeledField(
                    s.fieldDefaultModel,
                    defaultModel,
                    { defaultModel = it },
                    supportingText = s.fieldDefaultModelHint,
                )
                OutlinedTextField(
                    value = headersText,
                    onValueChange = { headersText = it },
                    label = { Text(s.fieldHeaders) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp),
                )
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    androidx.compose.material3.Switch(checked = enabled, onCheckedChange = { enabled = it })
                    androidx.compose.foundation.layout.Spacer(Modifier.width(Spacing.Small))
                    Text(s.fieldEnabled, style = MaterialTheme.typography.bodyMedium)
                }
                androidx.compose.material3.HorizontalDivider()
                LabeledField(
                    s.apiKeyField,
                    keySecret,
                    { keySecret = it },
                    supportingText = s.apiKeyFieldHint,
                )
                if (problems.isNotEmpty()) {
                    Text(
                        problems.joinToString("\n"),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = problems.isEmpty(),
                onClick = {
                    runCatching { onSave(candidate, keySecret) }.onFailure { error = it.message }
                },
            ) { Text(s.save) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s.cancel) } },
    )
}

/** Parses `Name: value` lines into a header map, ignoring blank lines. */
internal fun parseHeaders(text: String): Map<String, String> =
    text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && it.contains(':') }
        .associate { line ->
            val idx = line.indexOf(':')
            line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }
