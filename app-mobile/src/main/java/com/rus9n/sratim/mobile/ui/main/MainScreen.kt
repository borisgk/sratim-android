package com.rus9n.sratim.mobile.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.rus9n.sratim.core.network.Library
import com.rus9n.sratim.core.viewmodel.MainViewModel
import com.rus9n.sratim.core.viewmodel.RecentlyWatchedUiModel
import com.rus9n.sratim.core.viewmodel.ServerChipUiModel
import com.rus9n.sratim.mobile.ui.common.MobilePrivacyPolicyFooter
import com.rus9n.sratim.mobile.update.MobileUpdateUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    updateUiState: MobileUpdateUiState = MobileUpdateUiState(),
    onCompleteUpdate: () -> Unit = {},
    onLibraryClick: (Int) -> Unit,
    onItemClick: (id: Int, type: String, showId: Int?) -> Unit = { _, _, _ -> },
    onSettingsClick: () -> Unit = {},
    onAddServerClick: () -> Unit = {},
    onSendToTvClick: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = { Text("Libraries") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black,
                    scrolledContainerColor = Color.Black,
                    titleContentColor = Color.White,
                    actionIconContentColor = Color.White,
                ),
                actions = {
                    ServerSwitcherPill(
                        activeLabel = uiState.activeServerLabel,
                        servers = uiState.servers,
                        onSelectServer = viewModel::switchServer,
                        onAddServerClick = onAddServerClick,
                        onSendToTvClick = onSendToTvClick,
                        onManageServersClick = onSettingsClick,
                    )
                    IconButton(onClick = viewModel::fetchLibraries) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = onSettingsClick) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (uiState.isLoading && uiState.libraries.isEmpty()) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else if (uiState.error != null && uiState.libraries.isEmpty()) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(text = uiState.error!!, color = MaterialTheme.colorScheme.error)
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = viewModel::fetchLibraries) { Text("Retry") }
                        OutlinedButton(onClick = onSettingsClick) { Text("Manage Servers") }
                    }
                }
                MobilePrivacyPolicyFooter(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (updateUiState.isDownloaded || updateUiState.isDownloading) {
                        item(
                            key = "mobile_update_banner",
                            contentType = "mobile_update_banner",
                        ) {
                            MobileUpdateBanner(
                                updateUiState = updateUiState,
                                onCompleteUpdate = onCompleteUpdate,
                            )
                        }
                    }

                    if (uiState.recentlyWatched.isNotEmpty()) {
                        item(
                            key = "recently_watched_section",
                            contentType = "recently_watched_section",
                        ) {
                            Text(
                                text = "Continue Watching",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(bottom = 12.dp),
                            )
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(
                                    items = uiState.recentlyWatched,
                                    key = { "${it.type}_${it.id}" },
                                    contentType = { it.type },
                                ) { item ->
                                    MobileRecentlyWatchedCard(
                                        item = item,
                                        onItemClick = onItemClick,
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Libraries",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(bottom = 12.dp),
                            )
                        }
                    }

                    items(
                        items = uiState.libraries,
                        key = { "lib_${it.id}" },
                        contentType = { "library" },
                    ) { library ->
                        MobileLibraryRowCard(
                            library = library,
                            onLibraryClick = onLibraryClick,
                        )
                    }

                    item(
                        key = "privacy_policy_footer",
                        contentType = "footer",
                    ) {
                        MobilePrivacyPolicyFooter(
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerSwitcherPill(
    activeLabel: String,
    servers: List<ServerChipUiModel>,
    onSelectServer: (String) -> Unit,
    onAddServerClick: () -> Unit,
    onSendToTvClick: () -> Unit,
    onManageServersClick: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        Surface(
            onClick = { expanded = true },
            shape = RoundedCornerShape(50),
            color = Color.White.copy(alpha = 0.12f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
            modifier = Modifier.widthIn(max = 160.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF4CAF50)),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = activeLabel,
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = "Switch server",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            servers.forEach { server ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = server.label,
                                fontWeight = if (server.isActive) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = server.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    trailingIcon = if (server.isActive) {
                        {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Active",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelectServer(server.id)
                    },
                )
            }

            if (servers.isNotEmpty()) {
                HorizontalDivider()
            }

            DropdownMenuItem(
                text = { Text("Add Server") },
                leadingIcon = {
                    Icon(imageVector = Icons.Default.Add, contentDescription = null)
                },
                onClick = {
                    expanded = false
                    onAddServerClick()
                },
            )
            if (servers.isNotEmpty()) {
                DropdownMenuItem(
                    text = { Text("Send to TV…") },
                    leadingIcon = {
                        Icon(imageVector = Icons.Default.QrCodeScanner, contentDescription = null)
                    },
                    onClick = {
                        expanded = false
                        onSendToTvClick()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Manage Servers…") },
                leadingIcon = {
                    Icon(imageVector = Icons.Default.Settings, contentDescription = null)
                },
                onClick = {
                    expanded = false
                    onManageServersClick()
                },
            )
        }
    }
}

@Composable
private fun MobileLibraryRowCard(
    library: Library,
    onLibraryClick: (Int) -> Unit,
) {
    ElevatedCard(
        onClick = { onLibraryClick(library.id) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(text = library.name, style = MaterialTheme.typography.titleLarge)
            Text(text = library.type, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun MobileRecentlyWatchedCard(
    item: RecentlyWatchedUiModel,
    onItemClick: (id: Int, type: String, showId: Int?) -> Unit,
) {
    ElevatedCard(
        onClick = { onItemClick(item.id, item.type, item.showId) },
        modifier = Modifier.width(110.dp),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f),
            ) {
                if (item.posterUrl.isNotEmpty()) {
                    AsyncImage(
                        model = item.posterUrl,
                        contentDescription = item.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.DarkGray),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(item.title, style = MaterialTheme.typography.labelMedium)
                    }
                }

                if (item.progressPercent > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .align(Alignment.BottomCenter)
                            .background(Color.Black.copy(alpha = 0.6f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction = (item.progressPercent / 100f).coerceIn(0f, 1f))
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
            }

            Column(modifier = Modifier.padding(6.dp)) {
                Text(
                    text = item.showTitle ?: item.title,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.type == "episode") {
                    val subtitle = if (item.season != null && item.episode != null) {
                        "S${item.season}:E${item.episode}"
                    } else {
                        item.title
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun MobileUpdateBanner(
    updateUiState: MobileUpdateUiState,
    onCompleteUpdate: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF1A2421),
        border = BorderStroke(1.dp, Color(0xFF4CAF50).copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (updateUiState.isDownloaded) {
                            "Update ready to install"
                        } else {
                            "Downloading Sratim update…"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                    Text(
                        text = if (updateUiState.isDownloaded) {
                            "Restart Sratim to finish updating."
                        } else {
                            "You can keep browsing while it downloads."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.LightGray,
                    )
                }

                if (updateUiState.isDownloaded) {
                    Button(
                        onClick = onCompleteUpdate,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("Restart")
                    }
                }
            }

            if (updateUiState.isDownloading) {
                Spacer(modifier = Modifier.height(10.dp))
                val progress = updateUiState.downloadProgress
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}
