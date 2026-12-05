package dev.providergo.desktop.ui.pages

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import dev.providergo.core.freemodel.FreeAuth
import dev.providergo.core.freemodel.FreeChannel
import dev.providergo.core.freemodel.FreeChannelState
import dev.providergo.core.freemodel.FreeCredential
import dev.providergo.core.freemodel.FreeLoginClient
import dev.providergo.core.freemodel.FreeLoginException
import dev.providergo.core.freemodel.LoginStyle
import dev.providergo.core.freemodel.PendingLogin
import dev.providergo.desktop.i18n.format
import dev.providergo.desktop.i18n.strings
import dev.providergo.desktop.state.AppState
import dev.providergo.desktop.state.UiMessage
import dev.providergo.desktop.theme.Spacing
import dev.providergo.desktop.ui.components.EmptyState
import dev.providergo.desktop.ui.components.PageHeading
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Free-model channels: keyless pools and account logins.
 *
 * The page is explicit about which channels work without setup, which need a
 * login, and what each upstream does with prompts, because a free pool that
 * silently logs prompts is not something to hide.
 */
@Composable
internal fun FreeModelsPage(state: AppState, scope: CoroutineScope) {
    val s = strings
    val channels by state.freeChannels.collectAsState()
    var loggingIn by remember { mutableStateOf<FreeChannel?>(null) }
    var manualToken by remember { mutableStateOf<FreeChannel?>(null) }
    var signingOut by remember { mutableStateOf<FreeChannel?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Large)) {
        PageHeading(title = s.freeModelsTitle, subtitle = s.freeModelsSubtitle)

        if (channels.isEmpty()) {
            EmptyState(title = s.freeModelsNoneTitle, body = s.freeModelsNoneBody)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.Medium)) {
                channels.forEach { ui ->
                    FreeChannelCard(
                        ui = ui,
                        onToggle = { enabled ->
                            scope.launch {
                                runCatching { state.setFreeChannelEnabled(ui.channel.id, enabled) }
                                    .onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.failed)) }
                            }
                        },
                        onLogin = { loggingIn = ui.channel },
                        onManualToken = { manualToken = ui.channel },
                        onSignOut = { signingOut = ui.channel },
                    )
                }
            }
        }
    }

    loggingIn?.let { channel ->
        DeviceLoginDialog(
            channel = channel,
            state = state,
            scope = scope,
            onDismiss = { loggingIn = null },
        )
    }

    manualToken?.let { channel ->
        ManualTokenDialog(
            channel = channel,
            onSave = { token ->
                scope.launch {
                    runCatching { state.saveFreeCredential(channel, FreeCredential(accessToken = token)) }
                        .onSuccess { state.notify(UiMessage(UiMessage.Kind.INFO, s.freeSignedIn)) }
                        .onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.couldNotAddKey)) }
                }
            },
            onDismiss = { manualToken = null },
        )
    }

    signingOut?.let { channel ->
        AlertDialog(
            onDismissRequest = { signingOut = null },
            title = { Text(format(s.freeSignOutTitle, "name" to channel.name)) },
            text = { Text(s.freeSignOutBody) },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            runCatching { state.signOutFreeChannel(channel) }
                                .onSuccess { state.notify(UiMessage(UiMessage.Kind.INFO, s.freeSignedOut)) }
                                .onFailure { state.notify(UiMessage(UiMessage.Kind.ERROR, it.message ?: s.failed)) }
                        }
                        signingOut = null
                    },
                ) { Text(s.freeSignOut, color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { signingOut = null }) { Text(s.cancel) } },
        )
    }
}

@Composable
private fun FreeChannelCard(
    ui: AppState.FreeChannelUi,
    onToggle: (Boolean) -> Unit,
    onLogin: () -> Unit,
    onManualToken: () -> Unit,
    onSignOut: () -> Unit,
) {
    val s = strings
    val handler = LocalUriHandler.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(
            modifier = Modifier.padding(Spacing.Medium),
            verticalArrangement = Arrangement.spacedBy(Spacing.Small),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(ui.channel.name, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.width(Spacing.Small))
                        StatusBadge(
                            text = when {
                                !ui.enabled -> s.freeBadgeDisabled
                                ui.needsLogin -> s.freeBadgeNeedsLogin
                                ui.signedIn -> s.freeBadgeSignedIn
                                ui.channel.auth == FreeAuth.NONE -> s.freeBadgeKeyless
                                else -> s.freeBadgeReady
                            },
                            tone = when {
                                !ui.enabled -> BadgeTone.NEUTRAL
                                ui.needsLogin -> BadgeTone.WARN
                                ui.active -> BadgeTone.OK
                                else -> BadgeTone.NEUTRAL
                            },
                        )
                    }
                    Text(
                        ui.channel.baseUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = ui.enabled, onCheckedChange = onToggle)
            }

            ui.channel.quotaNote?.let { note ->
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            ui.accountLabel?.let { label ->
                Text(
                    format(s.freeAccountLine, "account" to label),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            HorizontalDivider()

            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                if (ui.channel.website.isNotBlank()) {
                    TextButton(onClick = { runCatching { handler.openUri(ui.channel.website) } }) {
                        Text(s.freeOpenWebsite)
                    }
                }
                when {
                    ui.channel.auth == FreeAuth.DEVICE_CODE && ui.signedIn -> {
                        OutlinedButton(onClick = onSignOut) { Text(s.freeSignOut) }
                    }
                    ui.channel.auth == FreeAuth.DEVICE_CODE -> {
                        Button(onClick = onLogin) { Text(s.freeSignIn) }
                        TextButton(onClick = onManualToken) { Text(s.freePasteToken) }
                    }
                    ui.channel.auth == FreeAuth.STATIC_TOKEN -> {
                        TextButton(onClick = onManualToken) { Text(s.freeOverrideToken) }
                    }
                    else -> Unit
                }
            }
        }
    }
}

/** A compact status pill. */
@Composable
private fun StatusBadge(text: String, tone: BadgeTone) {
    val (bg, fg) = when (tone) {
        BadgeTone.OK -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        BadgeTone.WARN -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        BadgeTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = bg, shape = MaterialTheme.shapes.small) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = Spacing.Small, vertical = Spacing.ExtraSmall),
        )
    }
}

private enum class BadgeTone { OK, WARN, NEUTRAL }

/**
 * Runs a device-code login and shows the verification URL / user code.
 *
 * The flow opens the vendor page in the browser and polls in the background; the
 * dialog reports each state rather than closing silently, so a user who never
 * finishes knows why nothing happened.
 */
@Composable
private fun DeviceLoginDialog(
    channel: FreeChannel,
    state: AppState,
    scope: CoroutineScope,
    onDismiss: () -> Unit,
) {
    val s = strings
    val handler = LocalUriHandler.current
    var pending by remember { mutableStateOf<PendingLogin?>(null) }
    // The typed failure is kept so the message can be localised; the raw
    // vendor text stays only for the unclassified case.
    var error by remember { mutableStateOf<FreeLoginException?>(null) }
    var busy by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    val client = remember { FreeLoginClient() }

    // SMS channels cannot start a flow without a phone number; they render a
    // form instead of the polling view.
    var phone by remember { mutableStateOf("") }
    var smsCode by remember { mutableStateOf("") }
    var msgId by remember { mutableStateOf<String?>(null) }
    var sendingCode by remember { mutableStateOf(false) }

    val isSms = channel.loginStyle == LoginStyle.SMS_CODE

    // Start the flow once when the dialog opens (SMS channels wait for input).
    androidx.compose.runtime.LaunchedEffect(channel.id) {
        if (isSms) return@LaunchedEffect
        busy = true
        error = null
        runCatching { client.start(channel) }
            .onSuccess { started ->
                pending = started
                // A QR flow shows the image in-app; a redirect flow opens the
                // browser. Opening a QR page in the browser would be useless.
                if (!started.isQrCode) {
                    runCatching { handler.openUri(started.verificationUri) }
                }
                busy = false
                scope.launch {
                    busy = true
                    try {
                        val credential = started.poll()
                        state.saveFreeCredential(channel, credential)
                        finished = true
                        state.notify(UiMessage(UiMessage.Kind.INFO, s.freeSignedIn))
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (failure: FreeLoginException) {
                        error = failure
                    } catch (failure: Exception) {
                        error = FreeLoginException(failure.message ?: s.failed)
                    } finally {
                        busy = false
                    }
                }
            }
            .onFailure {
                error = it as? FreeLoginException ?: FreeLoginException(it.message ?: s.failed)
                busy = false
            }
    }

    AlertDialog(
        onDismissRequest = {
            pending?.cancel?.invoke()
            if (!busy) onDismiss()
        },
        title = { Text(format(s.freeLoginTitle, "name" to channel.name)) },
        text = {
            Column(
                modifier = Modifier.width(420.dp),
                verticalArrangement = Arrangement.spacedBy(Spacing.Small),
            ) {
                when {
                    finished -> Text(s.freeLoginDone)
                    isSms -> Unit
                    busy && pending == null -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.Small),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(s.freeLoginStarting)
                    }
                    busy -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.Small),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(s.freeLoginWaiting)
                    }
                    error == null -> Text(s.freeLoginReady)
                }

                if (isSms && !finished) {
                    SmsLoginForm(
                        phone = phone,
                        onPhoneChange = { phone = it },
                        code = smsCode,
                        onCodeChange = { smsCode = it },
                        msgId = msgId,
                        sending = sendingCode,
                        onSendCode = {
                            sendingCode = true
                            scope.launch {
                                runCatching { client.startLoomySms(phone.trim()) }
                                    .onSuccess { id ->
                                        msgId = id
                                        state.notify(UiMessage(UiMessage.Kind.INFO, s.freeLoginCodeSent))
                                    }
                                    .onFailure { error = it as? FreeLoginException ?: FreeLoginException(it.message ?: s.failed) }
                                sendingCode = false
                            }
                        },
                        onSubmit = {
                            scope.launch {
                                runCatching { client.finishLoomySms(phone.trim(), smsCode.trim(), msgId!!) }
                                    .onSuccess { credential ->
                                        state.saveFreeCredential(channel, credential)
                                        finished = true
                                        state.notify(UiMessage(UiMessage.Kind.INFO, s.freeSignedIn))
                                    }
                                    .onFailure { error = it as? FreeLoginException ?: FreeLoginException(it.message ?: s.failed) }
                            }
                        },
                    )
                }

                // A completed flow must render only the "signed in" line; the
                // pending block would otherwise keep showing the countdown and
                // a button that reopens an already-consumed authorize URL.
                if (!finished) pending?.let { started ->
                    // Several vendor flows expire in minutes (ZCode's is five),
                    // and a late authorization fails at the vendor's callback
                    // with an opaque error. Showing the remaining time turns that
                    // into a recoverable situation.
                    ExpiryHint(started.expiresAtMillis)
                    if (started.isQrCode) {
                        Text(s.freeLoginScanQr, style = MaterialTheme.typography.bodySmall)
                        QrImage(
                            payload = started.verificationUri,
                            modifier = Modifier.size(200.dp).align(Alignment.CenterHorizontally),
                        )
                    } else {
                        Text(s.freeLoginStep1, style = MaterialTheme.typography.bodySmall)
                        Text(
                            started.verificationUri,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        started.userCode?.let { code ->
                            Text(
                                format(s.freeLoginCode, "code" to code),
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        OutlinedButton(onClick = {
                            runCatching { handler.openUri(started.verificationUri) }
                        }) { Text(s.freeLoginReopen) }
                    }
                }

                error?.let {
                    Text(
                        loginErrorText(it, s),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    pending?.cancel?.invoke()
                    onDismiss()
                },
                enabled = !busy || finished,
            ) { Text(if (finished) s.close else s.cancel) }
        },
    )
}

/**
 * Renders a sign-in failure in the active locale.
 *
 * Vendor detail is only shown when the failure is unclassified: the typed kinds
 * are the parts every locale can state, and the raw text may be in the vendor's
 * own language.
 */
private fun loginErrorText(failure: FreeLoginException, s: dev.providergo.desktop.i18n.Strings): String =
    when (failure.kind) {
        dev.providergo.core.freemodel.LoginFailure.TIMEOUT -> s.freeLoginErrorTimeout
        dev.providergo.core.freemodel.LoginFailure.CANCELLED -> s.freeLoginErrorCancelled
        dev.providergo.core.freemodel.LoginFailure.CONNECT -> s.freeLoginErrorConnect
        dev.providergo.core.freemodel.LoginFailure.HTTP -> s.freeLoginErrorHttp
        dev.providergo.core.freemodel.LoginFailure.UNSUPPORTED -> s.freeLoginErrorUnsupported
        dev.providergo.core.freemodel.LoginFailure.UPSTREAM -> failure.message ?: s.failed
    }

/**
 * A live countdown for a login flow's deadline.
 *
 * Vendor flows carry a short server-side TTL, so an authorization finished late
 * fails at the vendor's callback with an error the app cannot interpret. The
 * countdown makes the deadline visible before that happens.
 */
@Composable
private fun ExpiryHint(expiresAtMillis: Long) {
    val s = strings
    var remainingMillis by remember(expiresAtMillis) {
        mutableStateOf(expiresAtMillis - System.currentTimeMillis())
    }
    androidx.compose.runtime.LaunchedEffect(expiresAtMillis) {
        while (remainingMillis > 0) {
            kotlinx.coroutines.delay(1_000)
            remainingMillis = expiresAtMillis - System.currentTimeMillis()
        }
    }
    if (remainingMillis > 0) {
        val minutes = ((remainingMillis + 59_999) / 60_000).toInt()
        Text(
            format(s.freeLoginExpiresIn, "minutes" to minutes.toString()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Lets the user paste a token directly, for a channel whose flow is unavailable. */@Composable
private fun ManualTokenDialog(
    channel: FreeChannel,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val s = strings
    var token by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(format(s.freeTokenTitle, "name" to channel.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
                Text(s.freeTokenBody, style = MaterialTheme.typography.bodySmall)
                dev.providergo.desktop.ui.components.LabeledField(
                    label = s.freeTokenField,
                    value = token,
                    onValueChange = { token = it },
                    supportingText = s.freeTokenHint,
                )
            }
        },
        confirmButton = {
            Button(
                enabled = token.isNotBlank(),
                onClick = {
                    onSave(token.trim())
                    onDismiss()
                },
            ) { Text(s.save) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s.cancel) } },
    )
}

/**
 * Renders [payload] as a QR code.
 *
 * The matrix is computed once per payload and drawn as a grid of squares; no
 * bitmap round trip is needed, which keeps it crisp at any size.
 */
@Composable
private fun QrImage(payload: String, modifier: Modifier = Modifier) {
    val matrix = remember(payload) {
        runCatching {
            val hints = mapOf(
                com.google.zxing.EncodeHintType.MARGIN to 1,
                com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8",
            )
            com.google.zxing.qrcode.QRCodeWriter().encode(
                payload,
                com.google.zxing.BarcodeFormat.QR_CODE,
                0,
                0,
                hints,
            )
        }.getOrNull()
    }
    val onSurface = MaterialTheme.colorScheme.onSurface
    Canvas(modifier = modifier) {
        val grid = matrix ?: return@Canvas
        val cell = size.minDimension / grid.width
        for (y in 0 until grid.height) {
            for (x in 0 until grid.width) {
                if (grid.get(x, y)) {
                    drawRect(
                        color = onSurface,
                        topLeft = androidx.compose.ui.geometry.Offset(x * cell, y * cell),
                        size = androidx.compose.ui.geometry.Size(cell, cell),
                    )
                }
            }
        }
    }
}

/**
 * The phone-number + SMS-code form used by channels that text a code.
 *
 * The two steps are separate because the upstream issues a `msgid` with the
 * code that the verification request must echo back.
 */
@Composable
private fun SmsLoginForm(
    phone: String,
    onPhoneChange: (String) -> Unit,
    code: String,
    onCodeChange: (String) -> Unit,
    msgId: String?,
    sending: Boolean,
    onSendCode: () -> Unit,
    onSubmit: () -> Unit,
) {
    val s = strings
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.Small)) {
        dev.providergo.desktop.ui.components.LabeledField(
            label = s.freeLoginPhone,
            value = phone,
            onValueChange = onPhoneChange,
            supportingText = s.freeLoginPhoneHint,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.Small)) {
            OutlinedButton(
                onClick = onSendCode,
                enabled = phone.isNotBlank() && !sending,
            ) { Text(s.freeLoginSendCode) }
        }
        if (msgId != null) {
            Text(s.freeLoginCodeSent, style = MaterialTheme.typography.bodySmall)
            dev.providergo.desktop.ui.components.LabeledField(
                label = s.freeLoginCodeField,
                value = code,
                onValueChange = onCodeChange,
            )
            Button(
                onClick = onSubmit,
                enabled = code.isNotBlank(),
            ) { Text(s.freeLoginSubmit) }
        }
    }
}
