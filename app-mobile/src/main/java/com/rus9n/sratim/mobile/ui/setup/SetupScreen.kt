package com.rus9n.sratim.mobile.ui.setup

import android.content.Context
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.rus9n.sratim.core.data.Config
import com.rus9n.sratim.core.viewmodel.ConnectionResult
import com.rus9n.sratim.core.viewmodel.SendToTvUiState
import com.rus9n.sratim.core.viewmodel.SetupMode
import com.rus9n.sratim.core.viewmodel.SetupUiState
import com.rus9n.sratim.core.viewmodel.SetupViewModel
import com.rus9n.sratim.mobile.update.MobileUpdateUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    viewModel: SetupViewModel,
    onComplete: () -> Unit,
    isSettings: Boolean = false,
    autoLaunchSendToTv: Boolean = false,
    updateUiState: MobileUpdateUiState = MobileUpdateUiState(),
    onCheckForUpdates: (() -> Unit)? = null,
    onCompleteUpdate: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    var pendingDeleteServer by remember { mutableStateOf<Config?>(null) }
    var hasAutoLaunchedScanner by rememberSaveable { mutableStateOf(false) }

    val startTvQrScan: () -> Unit = remember(context, viewModel) {
        {
            launchTvQrScanner(
                context = context,
                onQrScanned = viewModel::onTvPairingUrlScanned,
                onScannerUnavailable = viewModel::onSendToTvScannerError
            )
        }
    }

    LaunchedEffect(autoLaunchSendToTv, uiState.servers.isNotEmpty()) {
        if (autoLaunchSendToTv && !hasAutoLaunchedScanner && uiState.servers.isNotEmpty()) {
            hasAutoLaunchedScanner = true
            startTvQrScan()
        }
    }

    LaunchedEffect(uiState.isComplete) {
        if (uiState.isComplete) {
            onComplete()
        }
    }

    val canInterceptBack = (uiState.mode == SetupMode.AUTO_DISCOVERY && uiState.isScanningLan) ||
        uiState.currentStep > 0 ||
        onCancel != null ||
        (isSettings && uiState.mode == SetupMode.WIZARD && uiState.servers.isNotEmpty()) ||
        (!isSettings && uiState.mode == SetupMode.WIZARD && uiState.servers.isEmpty())

    BackHandler(enabled = canInterceptBack) {
        if (!viewModel.handleBack()) {
            onCancel?.invoke()
        }
    }

    val topBarTitle = when {
        !isSettings -> "Setup"
        uiState.mode == SetupMode.SERVER_LIST -> "Servers"
        uiState.editingServerId != null -> "Edit Server"
        else -> "Add Server"
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            if (isSettings) {
                TopAppBar(
                    title = { Text(topBarTitle) },
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (!viewModel.handleBack()) {
                                    onCancel?.invoke()
                                }
                            }
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Black,
                        titleContentColor = Color.White,
                        navigationIconContentColor = Color.White,
                        actionIconContentColor = Color.White
                    ),
                    actions = {
                        if (uiState.mode == SetupMode.SERVER_LIST && uiState.servers.isNotEmpty()) {
                            IconButton(onClick = startTvQrScan) {
                                Icon(
                                    imageVector = Icons.Default.QrCodeScanner,
                                    contentDescription = "Send to TV"
                                )
                            }
                        }
                    }
                )
            }
        }
    ) { padding ->
        when (uiState.mode) {
            SetupMode.SERVER_LIST -> {
                ServerManagementList(
                    uiState = uiState,
                    onSelectServer = viewModel::selectActiveServer,
                    onEditServer = viewModel::startEditServer,
                    onRequestDeleteServer = { pendingDeleteServer = it },
                    onAddServer = viewModel::startAddServer,
                    onSendToTv = startTvQrScan,
                    updateUiState = updateUiState,
                    onCheckForUpdates = onCheckForUpdates,
                    onCompleteUpdate = onCompleteUpdate,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .padding(padding)
                )
            }

            SetupMode.AUTO_DISCOVERY -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .padding(padding)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "Welcome to Sratim",
                        style = MaterialTheme.typography.headlineLarge
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    AutoDiscoveryStep(
                        isScanning = uiState.isScanningLan,
                        checkedHosts = uiState.scanCheckedHosts,
                        totalHosts = uiState.scanTotalHosts,
                        onSearchLocal = viewModel::startLanScan,
                        onManualSetup = viewModel::skipAutoDiscoveryToManualSetup
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "v${com.rus9n.sratim.mobile.BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.Gray,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
            }

            SetupMode.WIZARD, SetupMode.QR_PAIRING -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .padding(padding)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    if (!isSettings) {
                        Text(
                            text = "Sratim Setup",
                            style = MaterialTheme.typography.headlineLarge
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                    }

                    if (!uiState.autoDiscoveryNotice.isNullOrBlank() && uiState.currentStep == 0) {
                        Text(
                            text = uiState.autoDiscoveryNotice!!,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFFFB74D),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(bottom = 16.dp)
                        )
                    }

                    when (uiState.currentStep) {
                        0 -> ServerStep(
                            serverUrl = uiState.serverUrl,
                            displayName = uiState.displayName,
                            onServerUrlChange = viewModel::onServerUrlChange,
                            onDisplayNameChange = viewModel::onDisplayNameChange,
                            onNext = viewModel::nextStep
                        )
                        1 -> UsernameStep(
                            value = uiState.username,
                            onValueChange = viewModel::onUsernameChange,
                            onNext = viewModel::nextStep,
                            onBack = viewModel::previousStep
                        )
                        2 -> PasswordStep(
                            uiState = uiState,
                            onValueChange = viewModel::onPasswordChange,
                            onTest = viewModel::testConnection,
                            onNext = viewModel::nextStep,
                            onBack = viewModel::previousStep
                        )
                    }

                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "v${com.rus9n.sratim.mobile.BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.Gray,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
            }
        }
    }

    pendingDeleteServer?.let { server ->
        val label = uiState.serverLabels[server.id] ?: server.cleanHost
        val isLast = uiState.servers.size <= 1
        AlertDialog(
            onDismissRequest = { pendingDeleteServer = null },
            title = { Text("Remove Server?") },
            text = {
                Text(
                    if (isLast) {
                        "Remove \"$label\"? Since this is your only saved server, you will be returned to initial setup."
                    } else {
                        "Remove \"$label\" (${server.username}@${server.cleanHost})?"
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteServer = null
                        viewModel.deleteServer(server.id)
                    }
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteServer = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    SendToTvDialogs(
        uiState = uiState,
        sendState = uiState.sendToTv,
        onToggleServer = viewModel::toggleSendToTvServerSelection,
        onConfirmSend = viewModel::confirmSendSelectedServersToTv,
        onSubmitManualUrl = viewModel::onTvPairingUrlScanned,
        onOpenManualUrl = viewModel::openManualPairingUrlDialog,
        onRescan = {
            viewModel.dismissSendToTvDialog()
            startTvQrScan()
        },
        onDismiss = viewModel::dismissSendToTvDialog
    )
}

@Composable
private fun AutoDiscoveryStep(
    isScanning: Boolean,
    checkedHosts: Int,
    totalHosts: Int,
    onSearchLocal: () -> Unit,
    onManualSetup: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth()
    ) {
        if (!isScanning) {
            Text(
                text = "Find Local Server?",
                style = MaterialTheme.typography.titleLarge,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Sratim can automatically scan your Wi-Fi network for a local server and connect right away.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.LightGray,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(28.dp))
            Button(
                onClick = onSearchLocal,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Search, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Search Local Network")
            }
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = onManualSetup,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Enter Server Manually")
            }
        } else {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "Searching local network…",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White
            )
            if (totalHosts > 0) {
                Spacer(modifier = Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { (checkedHosts.toFloat() / totalHosts.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(0.8f)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Checked $checkedHosts of $totalHosts addresses",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.Gray
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
            OutlinedButton(
                onClick = onManualSetup,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Cancel & Set Up Manually")
            }
        }
    }
}

@Composable
private fun ServerManagementList(
    uiState: SetupUiState,
    onSelectServer: (String) -> Unit,
    onEditServer: (String) -> Unit,
    onRequestDeleteServer: (Config) -> Unit,
    onAddServer: () -> Unit,
    onSendToTv: () -> Unit,
    updateUiState: MobileUpdateUiState,
    onCheckForUpdates: (() -> Unit)?,
    onCompleteUpdate: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(
                items = uiState.servers,
                key = { it.id }
            ) { server ->
                val isActive = server.id == uiState.activeServerId
                val label = uiState.serverLabels[server.id] ?: server.cleanHost
                ServerProfileCard(
                    server = server,
                    label = label,
                    isActive = isActive,
                    onSelect = { onSelectServer(server.id) },
                    onEdit = { onEditServer(server.id) },
                    onDelete = { onRequestDeleteServer(server) }
                )
            }

            item(key = "add_server_button") {
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = onAddServer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Add Server")
                }

                if (uiState.servers.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onSendToTv,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Send to TV via QR Code")
                    }
                }
            }
        }

        if (onCheckForUpdates != null) {
            Spacer(modifier = Modifier.height(8.dp))
            if (updateUiState.isDownloaded && onCompleteUpdate != null) {
                Button(
                    onClick = onCompleteUpdate,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Restart to Install Update")
                }
            } else {
                OutlinedButton(
                    onClick = onCheckForUpdates,
                    enabled = !updateUiState.isChecking && !updateUiState.isDownloading,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (updateUiState.isChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Checking for updates…")
                    } else if (updateUiState.isDownloading) {
                        Text("Downloading update…")
                    } else {
                        Text("Check for Updates")
                    }
                }
            }
            updateUiState.statusMessage?.let { status ->
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (updateUiState.isDownloaded) Color(0xFF81C784) else Color.LightGray,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                )
            }
        }

        Text(
            text = "v${com.rus9n.sratim.mobile.BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.labelSmall,
            color = Color.Gray,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(vertical = 8.dp)
        )
    }
}

@Composable
private fun ServerProfileCard(
    server: Config,
    label: String,
    isActive: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val border = if (isActive) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
    }

    Card(
        onClick = onSelect,
        shape = RoundedCornerShape(12.dp),
        border = border,
        colors = CardDefaults.cardColors(
            containerColor = if (isActive) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            } else {
                Color(0xFF161616)
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isActive) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Active server",
                            tint = Color(0xFF4CAF50),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${server.username} • ${server.cleanHost}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.LightGray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = "Edit server",
                    tint = Color.White
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Remove server",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
fun ServerStep(
    serverUrl: String,
    displayName: String,
    onServerUrlChange: (String) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onNext: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = "Server Address", style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(16.dp))
        OutlinedTextField(
            value = serverUrl,
            onValueChange = onServerUrlChange,
            label = { Text("Server URL") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = displayName,
            onValueChange = onDisplayNameChange,
            label = { Text("Display Name (optional)") },
            placeholder = { Text("e.g. Home Server") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = onNext,
            enabled = serverUrl.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Next")
        }
    }
}

@Composable
fun UsernameStep(value: String, onValueChange: (String) -> Unit, onNext: () -> Unit, onBack: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = "Login", style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(16.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text("Username") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Spacer(modifier = Modifier.height(24.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f)) { Text("Back") }
            Spacer(modifier = Modifier.width(16.dp))
            Button(onClick = onNext, enabled = value.isNotBlank(), modifier = Modifier.weight(1f)) { Text("Next") }
        }
    }
}

@Composable
fun PasswordStep(
    uiState: SetupUiState,
    onValueChange: (String) -> Unit,
    onTest: () -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit
) {
    val passwordState = rememberTextFieldState(initialText = uiState.password)
    val latestPassword by rememberUpdatedState(uiState.password)
    LaunchedEffect(passwordState) {
        snapshotFlow { passwordState.text.toString() }.collect { current ->
            if (current != latestPassword) {
                onValueChange(current)
            }
        }
    }
    LaunchedEffect(uiState.password) {
        if (passwordState.text.toString() != uiState.password) {
            passwordState.setTextAndPlaceCursorAtEnd(uiState.password)
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = "Finalize", style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(16.dp))
        OutlinedSecureTextField(
            state = passwordState,
            label = { Text("Password") },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(16.dp))

        if (uiState.testResult != null) {
            val color = if (uiState.testResult is ConnectionResult.Success) Color(0xFF4CAF50) else MaterialTheme.colorScheme.error
            val text = if (uiState.testResult is ConnectionResult.Success) "Connection successful!" else (uiState.testResult as ConnectionResult.Error).message
            Text(text = text, color = color, style = MaterialTheme.typography.bodyMedium)
            Spacer(modifier = Modifier.height(16.dp))
        }

        Button(
            onClick = onTest,
            enabled = !uiState.isTesting && uiState.password.isNotBlank() && uiState.loginCooldownSeconds == 0,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                when {
                    uiState.isTesting -> "Connecting..."
                    uiState.loginCooldownSeconds > 0 -> "Try again in ${uiState.loginCooldownSeconds}s"
                    else -> "Verify Credentials"
                }
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Row(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f)) { Text("Back") }
            Spacer(modifier = Modifier.width(16.dp))
            Button(
                onClick = onNext,
                enabled = uiState.testResult is ConnectionResult.Success,
                modifier = Modifier.weight(1f)
            ) { Text("Save") }
        }
    }
}

@Composable
private fun SendToTvDialogs(
    uiState: SetupUiState,
    sendState: SendToTvUiState,
    onToggleServer: (String) -> Unit,
    onConfirmSend: () -> Unit,
    onSubmitManualUrl: (String) -> Unit,
    onOpenManualUrl: () -> Unit,
    onRescan: () -> Unit,
    onDismiss: () -> Unit
) {
    when {
        sendState.isConnectingToTv -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Connecting to TV…") },
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                        Text("Handshaking with your TV on the local network…")
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                }
            )
        }

        sendState.successMessage != null -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("TV Configured") },
                text = { Text(sendState.successMessage!!) },
                confirmButton = {
                    Button(onClick = onDismiss) {
                        Text("Done")
                    }
                }
            )
        }

        sendState.target != null && sendState.tvPublicKey.isNotBlank() -> {
            AlertDialog(
                onDismissRequest = {
                    if (!sendState.isSending) onDismiss()
                },
                title = { Text("Send to ${sendState.tvDeviceName}") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Select the server profiles to configure on your TV:",
                            style = MaterialTheme.typography.bodyMedium
                        )

                        uiState.servers.forEach { server ->
                            val checked = server.id in sendState.selectedServerIds
                            val label = uiState.serverLabels[server.id] ?: server.cleanHost
                            val isMobileActive = server.id == uiState.activeServerId

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !sendState.isSending) {
                                        onToggleServer(server.id)
                                    }
                                    .padding(vertical = 4.dp, horizontal = 2.dp)
                            ) {
                                Checkbox(
                                    checked = checked,
                                    enabled = !sendState.isSending,
                                    onCheckedChange = { onToggleServer(server.id) }
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            append(server.username)
                                            append(" • ")
                                            append(server.cleanHost)
                                            if (isMobileActive) append(" • Primary")
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        if (!sendState.errorMessage.isNullOrBlank()) {
                            Text(
                                text = sendState.errorMessage!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = onConfirmSend,
                        enabled = !sendState.isSending && sendState.selectedServerIds.isNotEmpty()
                    ) {
                        if (sendState.isSending) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Verifying…")
                        } else {
                            Text("Send (${sendState.selectedServerIds.size})")
                        }
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !sendState.isSending
                    ) {
                        Text("Cancel")
                    }
                }
            )
        }

        sendState.showManualUrlDialog -> {
            var urlInput by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Enter TV Pairing URL") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!sendState.errorMessage.isNullOrBlank()) {
                            Text(
                                text = sendState.errorMessage!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            label = { Text("Pairing URL (http://...)") },
                            placeholder = { Text("http://10.0.0.8:54321/pair?t=...") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { onSubmitManualUrl(urlInput) },
                        enabled = urlInput.isNotBlank()
                    ) {
                        Text("Connect")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                }
            )
        }

        !sendState.errorMessage.isNullOrBlank() -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Could Not Pair TV") },
                text = { Text(sendState.errorMessage!!) },
                confirmButton = {
                    Button(onClick = onRescan) {
                        Text("Scan Again")
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = onOpenManualUrl) {
                            Text("Enter URL")
                        }
                        TextButton(onClick = onDismiss) {
                            Text("Close")
                        }
                    }
                }
            )
        }
    }
}

private fun launchTvQrScanner(
    context: Context,
    onQrScanned: (String) -> Unit,
    onScannerUnavailable: (String) -> Unit
) {
    try {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        val scanner = GmsBarcodeScanning.getClient(context, options)
        scanner.startScan()
            .addOnSuccessListener { barcode ->
                val raw = barcode.rawValue
                if (!raw.isNullOrBlank()) {
                    onQrScanned(raw)
                }
            }
            .addOnFailureListener { err ->
                Log.w("SetupScreen", "QR scanner failed", err)
                onScannerUnavailable(
                    err.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: "QR scanner is initializing. You can retry or enter the TV pairing URL manually."
                )
            }
    } catch (e: Exception) {
        Log.e("SetupScreen", "Failed to launch QR scanner", e)
        onScannerUnavailable("QR scanner is unavailable on this device. Enter the TV pairing URL manually.")
    }
}

