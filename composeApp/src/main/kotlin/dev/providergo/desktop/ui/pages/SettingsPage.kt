package dev.providergo.desktop.ui.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.providergo.core.settings.AppSettings
import dev.providergo.core.settings.Language
import dev.providergo.core.settings.ThemeMode
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.components.LabeledField
import dev.providergo.desktop.ui.components.PageHeading
import dev.providergo.desktop.ui.components.Section
import dev.providergo.desktop.ui.components.StatusLine

@Composable
internal fun SettingsPage(
    state: AppState,
    settings: AppSettings,
    isDarkTheme: Boolean,
    onSettingsChange: (AppSettings) -> Unit,
) {
    val s = strings
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Large)) {
        PageHeading(title = s.settingsTitle, subtitle = s.settingsSubtitle)

        Section(s.sectionAppearance) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.Medium),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Small),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            s.themeLabel,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.width(110.dp),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                            ThemeMode.entries.forEach { mode ->
                                val label = when (mode) {
                                    ThemeMode.SYSTEM -> s.themeSystem
                                    ThemeMode.LIGHT -> s.themeLight
                                    ThemeMode.DARK -> s.themeDark
                                }
                                FilterChip(
                                    selected = settings.theme == mode,
                                    onClick = { onSettingsChange(settings.copy(theme = mode)) },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                    Text(
                        if (isDarkTheme) s.currentlyDark else s.currentlyLight,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            s.languageLabel,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.width(110.dp),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                            Language.entries.forEach { language ->
                                val label = when (language) {
                                    Language.SYSTEM -> s.languageSystem
                                    Language.ENGLISH -> s.languageEnglish
                                    Language.CHINESE_TRADITIONAL -> "繁體中文"
                                    Language.CHINESE_SIMPLIFIED -> "简体中文"
                                }
                                FilterChip(
                                    selected = settings.language == language,
                                    onClick = { onSettingsChange(settings.copy(language = language)) },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                    Text(
                        s.languageHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    AccentPicker(
                        seedColor = settings.seedColor,
                        onSeedChange = { onSettingsChange(settings.copy(seedColor = it)) },
                    )
                }
            }
        }

        Section(s.sectionRetry) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.Medium),
                    verticalArrangement = Arrangement.spacedBy(Spacing.Small),
                ) {
                    Text(
                        s.retryDescription,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Medium)) {
                        LabeledField(
                            s.fieldMaxKeyAttempts,
                            settings.maxKeyAttemptsPerProvider.toString(),
                            { text -> text.toIntOrNull()?.let { onSettingsChange(settings.copy(maxKeyAttemptsPerProvider = it)) } },
                            modifier = Modifier.weight(1f),
                        )
                        LabeledField(
                            s.fieldMaxProviderAttempts,
                            settings.maxProviderAttempts.toString(),
                            { text -> text.toIntOrNull()?.let { onSettingsChange(settings.copy(maxProviderAttempts = it)) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Medium)) {
                        LabeledField(
                            s.fieldConnectTimeout,
                            settings.upstreamConnectTimeoutMillis.toString(),
                            { text -> text.toLongOrNull()?.let { onSettingsChange(settings.copy(upstreamConnectTimeoutMillis = it)) } },
                            modifier = Modifier.weight(1f),
                        )
                        LabeledField(
                            s.fieldRequestTimeout,
                            settings.upstreamRequestTimeoutMillis.toString(),
                            { text -> text.toLongOrNull()?.let { onSettingsChange(settings.copy(upstreamRequestTimeoutMillis = it)) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        Section(s.sectionStartup) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(Spacing.Medium)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(
                            checked = settings.autoStartGateway,
                            onCheckedChange = { onSettingsChange(settings.copy(autoStartGateway = it)) },
                        )
                        Spacer(Modifier.width(Spacing.Small))
                        Text(s.autoStartLabel, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        Section(s.sectionStorage) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.Medium),
                    verticalArrangement = Arrangement.spacedBy(Spacing.ExtraSmall),
                ) {
                    Text(
                        format(s.dataDirectory, "path" to state.paths.dataDir),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        format(
                            s.credentialBackendLine,
                            "backend" to state.credentials.backendName,
                            "security" to if (state.credentials.isSecure) {
                                s.securityProtected
                            } else {
                                s.securityUnprotected
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.credentials.isSecure) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                    StatusLine(s.keysNeverInSqlite, ok = true)
                }
            }
        }
    }
}

/**
 * Picks the seed colour the whole UI is derived from.
 *
 * A hue slider rather than a free colour wheel: the scheme generator only
 * meaningfully varies with hue (it fixes chroma per role), so a slider exposes
 * exactly the one degree of freedom the theme actually has, and cannot produce
 * an unreadable low-chroma seed by accident.
 */
@Composable
private fun AccentPicker(seedColor: Int?, onSeedChange: (Int?) -> Unit) {
    val s = strings
    val defaultSeed = 0xFF4956A3.toInt()
    val current = seedColor ?: defaultSeed
    val scheme = androidx.compose.runtime.remember(current) {
        dev.providergo.core.theme.SeedColors.from(current, dark = false)
    }
    val hue = androidx.compose.runtime.remember(current) {
        dev.providergo.core.theme.Hct.fromInt(current).hue.toFloat()
    }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                s.accentLabel,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.width(110.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                // A few one-tap presets, then the slider for anything else.
                AccentSwatch(androidx.compose.ui.graphics.Color(scheme.primary), selected = seedColor == null) { onSeedChange(null) }
                listOf(0xFF2E7D32.toInt(), 0xFFB3261E.toInt(), 0xFF6D4C41.toInt(), 0xFF00695C.toInt()).forEach { preset ->
                    AccentSwatch(
                        swatch = androidx.compose.ui.graphics.Color(preset),
                        selected = seedColor == preset,
                        onClick = { onSeedChange(preset) },
                    )
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.accentHue, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(110.dp))
            androidx.compose.material3.Slider(
                value = hue,
                onValueChange = { value ->
                    // Rebuild from the hue at the theme's own chroma so dragging
                    // never collapses to grey.
                    val argb = dev.providergo.core.theme.Hct.from(value.toDouble(), 48.0, 40.0).argb
                    onSeedChange(argb)
                },
                valueRange = 0f..360f,
                modifier = Modifier.weight(1f),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.accentPreview, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(110.dp))
            Surface(
                color = androidx.compose.ui.graphics.Color(scheme.primaryContainer),
                shape = MaterialTheme.shapes.large,
            ) {
                Text(
                    s.accentLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = androidx.compose.ui.graphics.Color(scheme.onPrimaryContainer),
                    modifier = Modifier.padding(horizontal = Spacing.Medium, vertical = Spacing.Small),
                )
            }
        }
        Text(
            s.accentHint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AccentSwatch(
    swatch: androidx.compose.ui.graphics.Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val s = strings
    Surface(
        color = swatch,
        shape = MaterialTheme.shapes.small,
        onClick = onClick,
        border = if (selected) {
            androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface)
        } else {
            null
        },
        modifier = Modifier.width(56.dp),
    ) {
        Text(
            if (selected) s.accentDefault else "",
            style = MaterialTheme.typography.labelSmall,
            color = androidx.compose.ui.graphics.Color.White,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = Spacing.ExtraSmall, vertical = Spacing.ExtraSmall),
        )
    }
}
