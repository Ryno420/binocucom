package com.parzival.binocucom.ui

import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import com.parzival.binocucom.pairing.PairingQr
import com.parzival.binocucom.security.DeviceAuth
import com.parzival.binocucom.security.findActivity
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.parzival.binocucom.BinocucomApp
import com.parzival.binocucom.BuildConfig
import com.parzival.binocucom.R
import com.parzival.binocucom.sound.FeedbackCue

private const val DEFAULT_URL = "https://your-pc.your-tailnet.ts.net"

@Composable
fun SettingsScreen(
    state: UiState,
    onScanned: (String) -> Unit,
    onScanError: (String) -> Unit,
    onPairManually: (url: String, token: String) -> Boolean,
    onTest: () -> Unit,
    onUnpair: () -> Unit,
    pairingQrPayload: () -> String?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val feedback = LocalFeedback.current
    val feedbackPrefs = remember(context) {
        (context.applicationContext as? BinocucomApp)?.feedbackPrefs
    }
    var url by rememberSaveable(state.serverUrl) { mutableStateOf(state.serverUrl ?: DEFAULT_URL) }
    // Deliberately not saveable: the token must not end up in the saved instance state.
    var token by remember { mutableStateOf("") }
    // Also never saved: holds the token while the pairing QR is on screen.
    var shownQr by remember { mutableStateOf<String?>(null) }
    var qrError by remember { mutableStateOf<String?>(null) }
    val lockPrefs = remember(context) { (context.applicationContext as? BinocucomApp)?.lockPrefs }

    shownQr?.let { payload -> PairingQrDialog(payload, onDismiss = { shownQr = null }) }

    LaunchedEffect(state.pairingError) {
        if (state.pairingError != null) {
            feedback?.play(FeedbackCue.Error, view)
        }
    }

    Column(
        modifier.imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusCard(state.status)
        state.pairingError?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }

        DuskCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Pair with PC", style = MaterialTheme.typography.titleMedium)
                Button(
                    onClick = {
                        val options = GmsBarcodeScannerOptions.Builder()
                            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                            .build()
                        GmsBarcodeScanning.getClient(context, options).startScan()
                            .addOnSuccessListener { code -> onScanned(code.rawValue.orEmpty()) }
                            .addOnFailureListener {
                                onScanError("The scanner isn't available right now. Try again, or paste the token.")
                            }
                    },
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Scan QR code") }

                Text(
                    "Or enter it by hand:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Server address") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("Token") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = { if (onPairManually(url, token)) token = "" },
                    enabled = token.isNotBlank(),
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Save") }
            }
        }

        if (state.serverUrl != null) {
            DuskCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Paired with ${state.serverUrl}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onTest, shape = CircleShape) { Text("Test connection") }
                        TextButton(onClick = onUnpair) { Text("Unpair") }
                    }
                    OutlinedButton(
                        onClick = {
                            qrError = null
                            val activity = context.findActivity() ?: return@OutlinedButton
                            DeviceAuth.authenticate(
                                activity = activity,
                                title = "Show pairing QR",
                                subtitle = "The QR holds your server token. Confirm it's you.",
                                onSuccess = { shownQr = pairingQrPayload() },
                                onFailure = { qrError = it },
                            )
                        },
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Show pairing QR (pair another phone)") }
                    qrError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        if (lockPrefs != null) {
            val lockOn by lockPrefs.lockEnabled.collectAsStateWithLifecycle()
            val canLock = remember(context) { DeviceAuth.isAvailable(context) }
            DuskCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Security", style = MaterialTheme.typography.titleMedium)
                    ToggleRow(
                        title = "App lock",
                        subtitle = if (canLock) {
                            "Fingerprint, face or screen lock when opening the app (after 1 minute away)"
                        } else {
                            "Set a screen lock on this phone to use this"
                        },
                        checked = lockOn && canLock,
                        onCheckedChange = lockPrefs::setLockEnabled,
                    )
                }
            }
        }

        if (feedbackPrefs != null) {
            val soundsOn by feedbackPrefs.soundsEnabled.collectAsStateWithLifecycle()
            val hapticsOn by feedbackPrefs.hapticsEnabled.collectAsStateWithLifecycle()
            DuskCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Feedback", style = MaterialTheme.typography.titleMedium)
                    ToggleRow(
                        title = "Sounds",
                        subtitle = "Subtle gadget clicks when the ringer is on",
                        checked = soundsOn,
                        onCheckedChange = feedbackPrefs::setSoundsEnabled,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ToggleRow(
                        title = "Haptics",
                        subtitle = "Light taps on actions and alerts",
                        checked = hapticsOn,
                        onCheckedChange = feedbackPrefs::setHapticsEnabled,
                    )
                }
            }
        }

        VersionRow()
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** Version number with the cross beside it. The cross stays. */
@Composable
private fun VersionRow() {
    Row(
        Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Icon(
            painterResource(R.drawable.ic_cross),
            contentDescription = "Cross",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Pairing QR for a second phone. Blocks screenshots while open and closes itself after a minute. */
@Composable
private fun PairingQrDialog(payload: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val bitmap = remember(payload) { PairingQr.bitmap(payload).asImageBitmap() }
    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    LaunchedEffect(payload) {
        delay(60_000)
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        title = { Text("Pair another phone") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.background(Color.White, RoundedCornerShape(12.dp)).padding(8.dp)) {
                    Image(bitmap, contentDescription = "Pairing QR code", modifier = Modifier.size(240.dp))
                }
                Text(
                    "On the other phone: Binocucom > Settings > Scan QR code. It needs Tailscale too. " +
                        "Closes in 1 minute.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}
