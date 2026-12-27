package com.rus9n.sratim.mobile.ui.setup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rus9n.sratim.core.data.Config
import com.rus9n.sratim.core.viewmodel.ConnectionResult
import com.rus9n.sratim.core.viewmodel.SetupMode
import com.rus9n.sratim.core.viewmodel.SetupUiState
import com.rus9n.sratim.core.viewmodel.SetupViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    viewModel: SetupViewModel,
    onComplete: () -> Unit,
    isSettings: Boolean = false,
    onCancel: (() -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsState()
    var pendingDeleteServer by remember { mutableStateOf<Config?>(null) }

    LaunchedEffect(uiState.isComplete) {
        if (uiState.isComplete) {
            onComplete()
        }
    }

    val canInterceptBack = uiState.currentStep > 0 ||
        onCancel != null ||
        (isSettings && uiState.mode == SetupMode.WIZARD && uiState.servers.isNotEmpty())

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
                        navigationIconContentColor = Color.White
                    )
                )
            }
        }
    ) { padding ->
        if (uiState.mode == SetupMode.SERVER_LIST) {
            ServerManagementList(
                uiState = uiState,
                onSelectServer = viewModel::selectActiveServer,
                onEditServer = viewModel::startEditServer,
                onRequestDeleteServer = { pendingDeleteServer = it },
                onAddServer = viewModel::startAddServer,
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .padding(padding)
            )
        } else {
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
                    Spacer(modifier = Modifier.height(32.dp))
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
}

@Composable
private fun ServerManagementList(
    uiState: SetupUiState,
    onSelectServer: (String) -> Unit,
    onEditServer: (String) -> Unit,
    onRequestDeleteServer: (Config) -> Unit,
    onAddServer: () -> Unit,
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
            enabled = !uiState.isTesting && uiState.password.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (uiState.isTesting) "Connecting..." else "Verify Credentials")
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
