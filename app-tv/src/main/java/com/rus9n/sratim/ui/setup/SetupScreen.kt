package com.rus9n.sratim.ui.setup

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.rus9n.sratim.core.data.Config
import com.rus9n.sratim.core.viewmodel.ConnectionResult
import com.rus9n.sratim.core.viewmodel.SetupMode
import com.rus9n.sratim.core.viewmodel.SetupUiState
import com.rus9n.sratim.core.viewmodel.SetupViewModel
import com.rus9n.sratim.ui.common.TvPrivacyPolicyFooter
import com.rus9n.sratim.ui.common.TvPrivacyPolicyModal
import com.rus9n.sratim.update.TvUpdateUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SetupScreen(
    viewModel: SetupViewModel,
    onComplete: () -> Unit,
    isSettings: Boolean = false,
    updateUiState: TvUpdateUiState = TvUpdateUiState(),
    onCheckForUpdates: (() -> Unit)? = null,
    onOpenPlayStoreUpdate: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsState()
    var pendingDeleteServer by remember { mutableStateOf<Config?>(null) }
    var showPrivacyPolicyModal by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.isComplete) {
        if (uiState.isComplete) {
            onComplete()
        }
    }

    val canInterceptBack = pendingDeleteServer != null ||
        (uiState.mode == SetupMode.AUTO_DISCOVERY && uiState.isScanningLan) ||
        uiState.mode == SetupMode.QR_PAIRING ||
        uiState.currentStep > 0 ||
        onCancel != null ||
        (isSettings && uiState.mode == SetupMode.WIZARD && uiState.servers.isNotEmpty()) ||
        (!isSettings && uiState.mode == SetupMode.WIZARD && uiState.servers.isEmpty())

    BackHandler(enabled = canInterceptBack) {
        if (pendingDeleteServer != null) {
            pendingDeleteServer = null
        } else if (!viewModel.handleBack()) {
            onCancel?.invoke()
        }
    }

    val headerTitle = when {
        !isSettings && uiState.mode == SetupMode.AUTO_DISCOVERY -> "Welcome to Sratim"
        uiState.mode == SetupMode.QR_PAIRING -> "Set Up with Phone"
        !isSettings -> "Welcome to Sratim"
        uiState.mode == SetupMode.SERVER_LIST -> "Servers"
        uiState.editingServerId != null -> "Edit Server"
        else -> "Add Server"
    }

    // Wrap in standard M3 MaterialTheme to provide colors to OutlinedTextField
    androidx.compose.material3.MaterialTheme(
        colorScheme = androidx.compose.material3.darkColorScheme(
            surface = Color.Transparent, // Let the TV Surface handle background
            onSurface = Color.White
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 48.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.displayMedium
                )
                Spacer(modifier = Modifier.height(24.dp))

                when (uiState.mode) {
                    SetupMode.SERVER_LIST -> {
                        TvServerManagementList(
                            uiState = uiState,
                            onSelectServer = viewModel::selectActiveServer,
                            onEditServer = viewModel::startEditServer,
                            onRequestDeleteServer = { pendingDeleteServer = it },
                            onAddServer = viewModel::startAddServer,
                            onDone = onCancel,
                            updateUiState = updateUiState,
                            onCheckForUpdates = onCheckForUpdates,
                            onOpenPlayStoreUpdate = onOpenPlayStoreUpdate,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    SetupMode.AUTO_DISCOVERY -> {
                        Spacer(modifier = Modifier.weight(0.4f))
                        TvAutoDiscoveryStep(
                            isScanning = uiState.isScanningLan,
                            checkedHosts = uiState.scanCheckedHosts,
                            totalHosts = uiState.scanTotalHosts,
                            onSearchLocal = viewModel::startLanScan,
                            onQrSetup = { viewModel.startQrPairing() },
                            onManualSetup = viewModel::skipAutoDiscoveryToManualSetup
                        )
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    SetupMode.QR_PAIRING -> {
                        Spacer(modifier = Modifier.weight(0.25f))
                        TvQrPairingStep(
                            uiState = uiState,
                            onRefreshQr = viewModel::refreshQrPairing,
                            onUseRemote = viewModel::switchFromQrToManualSetup,
                            onBack = if (isSettings || uiState.servers.isEmpty()) {
                                {
                                    if (!viewModel.handleBack()) {
                                        onCancel?.invoke()
                                    }
                                }
                            } else null
                        )
                        Spacer(modifier = Modifier.weight(0.75f))
                    }

                    SetupMode.WIZARD -> {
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
                                onNext = viewModel::nextStep,
                                onCancel = {
                                    if (!viewModel.handleBack()) {
                                        onCancel?.invoke()
                                    }
                                }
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
                    }
                }

                TvPrivacyPolicyFooter(
                    onOpenPrivacyPolicy = { showPrivacyPolicyModal = true },
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            pendingDeleteServer?.let { server ->
                val label = uiState.serverLabels[server.id] ?: server.cleanHost
                val isLast = uiState.servers.size <= 1
                TvConfirmDeleteModal(
                    label = label,
                    subtitle = "${server.username} • ${server.cleanHost}",
                    isLast = isLast,
                    onConfirm = {
                        pendingDeleteServer = null
                        viewModel.deleteServer(server.id)
                    },
                    onDismiss = { pendingDeleteServer = null }
                )
            }

            if (showPrivacyPolicyModal) {
                TvPrivacyPolicyModal(
                    onDismiss = { showPrivacyPolicyModal = false }
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvAutoDiscoveryStep(
    isScanning: Boolean,
    checkedHosts: Int,
    totalHosts: Int,
    onSearchLocal: () -> Unit,
    onQrSetup: () -> Unit,
    onManualSetup: () -> Unit
) {
    val primaryFocusRequester = remember { FocusRequester() }
    LaunchedEffect(isScanning) {
        yield()
        try {
            primaryFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(0.74f)
    ) {
        if (!isScanning) {
            Text(
                text = "Find Local Server Automatically?",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Sratim can scan your local network and connect automatically if a server is running on your LAN, or you can pair from your phone via QR code.",
                style = MaterialTheme.typography.bodyLarge,
                color = Color.LightGray,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(28.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Button(
                    onClick = onSearchLocal,
                    modifier = Modifier.focusRequester(primaryFocusRequester)
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Search Local Network")
                }
                Button(onClick = onQrSetup) {
                    Text("Set Up with QR Code")
                }
                Button(onClick = onManualSetup) {
                    Text("Enter with Remote")
                }
            }
        } else {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "Searching local network…",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White
            )
            if (totalHosts > 0) {
                Spacer(modifier = Modifier.height(16.dp))
                LinearProgressIndicator(
                    progress = { (checkedHosts.toFloat() / totalHosts.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(0.65f)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Checked $checkedHosts of $totalHosts addresses",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.Gray
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onQrSetup,
                modifier = Modifier.focusRequester(primaryFocusRequester)
            ) {
                Text("Cancel & Use QR Code")
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvQrPairingStep(
    uiState: SetupUiState,
    onRefreshQr: () -> Unit,
    onUseRemote: () -> Unit,
    onBack: (() -> Unit)?
) {
    val primaryActionFocus = remember { FocusRequester() }
    val qrUrl = uiState.qrPairingUrl

    val qrBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = qrUrl) {
        value = if (qrUrl.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                generateQrCodeBitmap(qrUrl)
            }
        }
    }

    LaunchedEffect(uiState.qrError != null) {
        yield()
        try {
            primaryActionFocus.requestFocus()
        } catch (_: Exception) {
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(0.84f)
    ) {
        if (!uiState.autoDiscoveryNotice.isNullOrBlank()) {
            Text(
                text = uiState.autoDiscoveryNotice!!,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFFFB74D),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 18.dp)
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(36.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF141418))
                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)), RoundedCornerShape(20.dp))
                .padding(horizontal = 32.dp, vertical = 28.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(224.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (qrBitmap != null) Color.White else Color(0xFF1F1F26))
                    .padding(10.dp)
            ) {
                when {
                    qrBitmap != null -> {
                        Image(
                            bitmap = qrBitmap!!,
                            contentDescription = "Server Pairing QR Code",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    uiState.qrError != null -> {
                        Text(
                            text = "QR Unavailable",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.LightGray,
                            textAlign = TextAlign.Center
                        )
                    }
                    else -> {
                        CircularProgressIndicator()
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Scan QR Code to Add Server",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )

                Text(
                    text = "• Phone Camera: Scan with any phone camera to open the setup form in your browser.\n" +
                        "• Sratim Mobile App: Open Servers → Send to TV to copy your saved servers in one tap.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.LightGray
                )

                when {
                    uiState.qrIsVerifying -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = "Verifying server connection…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF64B5F6)
                            )
                        }
                    }

                    uiState.qrPhoneConnected -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF4CAF50))
                            )
                            Text(
                                text = "Phone connected — waiting for server details…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF81C784)
                            )
                        }
                    }

                    uiState.qrError != null -> {
                        Text(
                            text = uiState.qrError!!,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFFF8A80),
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }

                    !uiState.qrLocalAddressLabel.isNullOrBlank() -> {
                        Text(
                            text = "Ready on local network (${uiState.qrLocalAddressLabel})",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.Gray,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (uiState.qrError != null) {
                        Button(
                            onClick = onRefreshQr,
                            modifier = Modifier.focusRequester(primaryActionFocus)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Refresh QR Code")
                        }
                        Button(onClick = onUseRemote) {
                            Text("Enter with Remote")
                        }
                    } else {
                        Button(
                            onClick = onUseRemote,
                            modifier = Modifier.focusRequester(primaryActionFocus)
                        ) {
                            Text("Enter with Remote")
                        }
                        Button(onClick = onRefreshQr) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Refresh QR")
                        }
                    }

                    if (onBack != null) {
                        Button(onClick = onBack) {
                            Text("Back")
                        }
                    }
                }
            }
        }
    }
}

private const val QR_BITMAP_SIZE_PX = 512

private fun generateQrCodeBitmap(content: String): ImageBitmap? {
    return try {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(
            content,
            BarcodeFormat.QR_CODE,
            QR_BITMAP_SIZE_PX,
            QR_BITMAP_SIZE_PX,
            hints
        )
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        val black = Color.Black.toArgb()
        val white = Color.White.toArgb()
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) black else white
            }
        }
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvServerManagementList(
    uiState: SetupUiState,
    onSelectServer: (String) -> Unit,
    onEditServer: (String) -> Unit,
    onRequestDeleteServer: (Config) -> Unit,
    onAddServer: () -> Unit,
    onDone: (() -> Unit)?,
    updateUiState: TvUpdateUiState,
    onCheckForUpdates: (() -> Unit)?,
    onOpenPlayStoreUpdate: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val firstActionFocusRequester = remember { FocusRequester() }
    LaunchedEffect(uiState.servers.size) {
        yield()
        try {
            firstActionFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(0.78f),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            itemsIndexed(
                items = uiState.servers,
                key = { _, srv -> srv.id }
            ) { index, server ->
                val isActive = server.id == uiState.activeServerId
                val label = uiState.serverLabels[server.id] ?: server.cleanHost
                val border = if (isActive) {
                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                } else {
                    BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isActive) Color(0xFF1A2438) else Color(0xFF151515))
                        .border(border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isActive) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF4CAF50))
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (isActive) {
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "ACTIVE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF4CAF50)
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

                    Spacer(modifier = Modifier.width(16.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!isActive) {
                            Button(
                                onClick = { onSelectServer(server.id) },
                                modifier = if (index == 0) {
                                    Modifier.focusRequester(firstActionFocusRequester)
                                } else Modifier
                            ) {
                                Text("Use")
                            }
                        }
                        Button(
                            onClick = { onEditServer(server.id) },
                            modifier = if (index == 0 && isActive) {
                                Modifier.focusRequester(firstActionFocusRequester)
                            } else Modifier
                        ) {
                            Text("Edit")
                        }
                        Button(onClick = { onRequestDeleteServer(server) }) {
                            Text("Remove")
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(
                onClick = onAddServer,
                modifier = if (uiState.servers.isEmpty()) {
                    Modifier.focusRequester(firstActionFocusRequester)
                } else Modifier
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Add Server")
            }

            if (updateUiState.availableVersion != null && onOpenPlayStoreUpdate != null) {
                Button(onClick = onOpenPlayStoreUpdate) {
                    Text("Update to ${updateUiState.availableVersion}")
                }
            } else if (onCheckForUpdates != null) {
                Button(
                    onClick = onCheckForUpdates,
                    enabled = !updateUiState.isChecking
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(if (updateUiState.isChecking) "Checking…" else "Check for Updates")
                }
            }

            if (onDone != null) {
                Button(onClick = onDone) {
                    Text("Back")
                }
            }
        }

        updateUiState.statusMessage?.let { status ->
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = if (updateUiState.availableVersion != null) Color(0xFF81C784) else Color.LightGray,
                textAlign = TextAlign.Center
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvConfirmDeleteModal(
    label: String,
    subtitle: String,
    isLast: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val cancelFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        yield()
        try {
            cancelFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.8f))
    ) {
        Column(
            modifier = Modifier
                .width(460.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF181818))
                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)), RoundedCornerShape(16.dp))
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Remove Server?",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = if (isLast) {
                    "Remove \"$label\" ($subtitle)? Since this is your only saved server, you will return to initial setup."
                } else {
                    "Remove \"$label\" ($subtitle)?"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Color.LightGray
            )
            Spacer(modifier = Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(cancelFocusRequester)
                ) {
                    Text("Cancel")
                }
                Button(onClick = onConfirm) {
                    Text("Remove")
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ServerStep(
    serverUrl: String,
    displayName: String,
    onServerUrlChange: (String) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onNext: () -> Unit,
    onCancel: (() -> Unit)? = null
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = "Step 1: Enter Server Address", style = MaterialTheme.typography.headlineSmall)
        Spacer(modifier = Modifier.height(16.dp))
        OutlinedTextField(
            value = serverUrl,
            onValueChange = onServerUrlChange,
            label = { androidx.compose.material3.Text("Server URL (e.g. 192.168.1.10)") },
            modifier = Modifier.fillMaxWidth(0.6f),
            singleLine = true,
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                cursorColor = Color.White
            )
        )
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = displayName,
            onValueChange = onDisplayNameChange,
            label = { androidx.compose.material3.Text("Display Name (optional, e.g. Home Server)") },
            modifier = Modifier.fillMaxWidth(0.6f),
            singleLine = true,
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                cursorColor = Color.White
            )
        )
        Spacer(modifier = Modifier.height(24.dp))
        Row {
            if (onCancel != null) {
                Button(onClick = onCancel) {
                    Text("Cancel")
                }
                Spacer(modifier = Modifier.width(16.dp))
            }
            Button(onClick = onNext, enabled = serverUrl.isNotBlank()) {
                Text("Next")
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun UsernameStep(
    value: String,
    onValueChange: (String) -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = "Step 2: Enter Username", style = MaterialTheme.typography.headlineSmall)
        Spacer(modifier = Modifier.height(16.dp))
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { androidx.compose.material3.Text("Username") },
            modifier = Modifier.fillMaxWidth(0.6f),
            singleLine = true,
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                cursorColor = Color.White
            )
        )
        Spacer(modifier = Modifier.height(24.dp))
        Row {
            Button(onClick = onBack) { Text("Back") }
            Spacer(modifier = Modifier.width(16.dp))
            Button(onClick = onNext, enabled = value.isNotBlank()) { Text("Next") }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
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
        Text(text = "Step 3: Enter Password", style = MaterialTheme.typography.headlineSmall)
        Spacer(modifier = Modifier.height(16.dp))
        OutlinedSecureTextField(
            state = passwordState,
            label = { androidx.compose.material3.Text("Password") },
            modifier = Modifier.fillMaxWidth(0.6f),
            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                cursorColor = Color.White
            )
        )
        Spacer(modifier = Modifier.height(24.dp))

        if (uiState.testResult != null) {
            val color = if (uiState.testResult is ConnectionResult.Success) Color.Green else Color.Red
            val text = if (uiState.testResult is ConnectionResult.Success) "Login Successful!" else (uiState.testResult as ConnectionResult.Error).message
            Text(text = text, color = color, style = MaterialTheme.typography.bodyMedium)
            Spacer(modifier = Modifier.height(16.dp))
        }

        Row {
            Button(onClick = onBack) { Text("Back") }
            Spacer(modifier = Modifier.width(16.dp))
            Button(
                onClick = onTest,
                enabled = !uiState.isTesting && uiState.loginCooldownSeconds == 0
            ) {
                Text(
                    when {
                        uiState.isTesting -> "Verifying..."
                        uiState.loginCooldownSeconds > 0 -> "Try again in ${uiState.loginCooldownSeconds}s"
                        else -> "Verify Login"
                    }
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Button(
                onClick = onNext,
                enabled = uiState.password.isNotBlank() && uiState.testResult is ConnectionResult.Success
            ) { Text("Save") }
        }
    }
}
