package com.rus9n.sratim.ui.main

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.rus9n.sratim.core.network.Library
import com.rus9n.sratim.core.viewmodel.MainViewModel
import com.rus9n.sratim.core.viewmodel.RecentlyWatchedUiModel
import com.rus9n.sratim.core.viewmodel.ServerChipUiModel
import com.rus9n.sratim.ui.common.TvPrivacyPolicyFooter
import com.rus9n.sratim.ui.common.TvPrivacyPolicyModal
import com.rus9n.sratim.update.TvUpdateUiState
import kotlinx.coroutines.yield

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    updateUiState: TvUpdateUiState = TvUpdateUiState(),
    onUpdateClick: () -> Unit = {},
    onSnoozeUpdateClick: () -> Unit = {},
    onLibraryClick: (Int) -> Unit,
    onItemClick: (id: Int, type: String, showId: Int?) -> Unit = { _, _, _ -> },
    onSettingsClick: () -> Unit = {},
    onAddServerClick: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val scrollState = rememberScrollState()
    val firstContentFocusRequester = remember { FocusRequester() }
    val serverSwitcherFocusRequester = remember { FocusRequester() }
    val settingsFocusRequester = remember { FocusRequester() }
    val updateNowFocusRequester = remember { FocusRequester() }
    val updateLaterFocusRequester = remember { FocusRequester() }
    val hasUpdateBanner = !updateUiState.availableVersion.isNullOrBlank()
    var hasRequestedInitialFocus by rememberSaveable { mutableStateOf(false) }
    var showServerSwitcherModal by remember { mutableStateOf(false) }
    var showPrivacyPolicyModal by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.activeServerId) {
        hasRequestedInitialFocus = false
    }

    val hasContent = uiState.recentlyWatched.isNotEmpty() || uiState.libraries.isNotEmpty()
    LaunchedEffect(hasContent, uiState.activeServerId) {
        if (hasContent && !hasRequestedInitialFocus && !showServerSwitcherModal) {
            hasRequestedInitialFocus = true
            yield()
            try {
                firstContentFocusRequester.requestFocus()
            } catch (_: Exception) {
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (uiState.isLoading && uiState.libraries.isEmpty()) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        } else if (uiState.error != null && uiState.libraries.isEmpty()) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = uiState.error!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(bottom = 16.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Button(onClick = viewModel::fetchLibraries) {
                        Text("Retry")
                    }
                    ServerSwitcherHeaderButton(
                        activeLabel = uiState.activeServerLabel,
                        onClick = { showServerSwitcherModal = true },
                    )
                    Button(onClick = onSettingsClick) {
                        Text("Settings")
                    }
                }
            }
            TvPrivacyPolicyFooter(
                onOpenPrivacyPolicy = { showPrivacyPolicyModal = true },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(vertical = 36.dp),
            ) {
                updateUiState.availableVersion?.let { latestVersion ->
                    TvUpdateAvailableBanner(
                        versionTag = latestVersion,
                        updateNowFocusRequester = updateNowFocusRequester,
                        updateLaterFocusRequester = updateLaterFocusRequester,
                        downTargetFocusRequester = serverSwitcherFocusRequester,
                        onUpdateClick = onUpdateClick,
                        onLaterClick = {
                            onSnoozeUpdateClick()
                            try {
                                firstContentFocusRequester.requestFocus()
                            } catch (_: Exception) {
                            }
                        },
                        modifier = Modifier.padding(start = 48.dp, end = 48.dp, bottom = 20.dp),
                    )
                }

                if (uiState.recentlyWatched.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 48.dp, end = 48.dp, bottom = 20.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Continue Watching",
                            style = MaterialTheme.typography.displayMedium,
                        )
                        HeaderActionRow(
                            activeServerLabel = uiState.activeServerLabel,
                            onServerSwitcherClick = { showServerSwitcherModal = true },
                            onSettingsClick = onSettingsClick,
                            serverSwitcherFocusRequester = serverSwitcherFocusRequester,
                            settingsFocusRequester = settingsFocusRequester,
                            firstContentFocusRequester = firstContentFocusRequester,
                            upTargetFocusRequester = if (hasUpdateBanner) updateNowFocusRequester else null,
                        )
                    }

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.focusProperties { up = serverSwitcherFocusRequester },
                    ) {
                        itemsIndexed(
                            items = uiState.recentlyWatched,
                            key = { _, item -> "${item.type}_${item.id}" },
                            contentType = { _, item -> item.type },
                        ) { index, item ->
                            RecentlyWatchedCard(
                                item = item,
                                onItemClick = onItemClick,
                                modifier = if (index == 0) {
                                    Modifier.focusRequester(firstContentFocusRequester)
                                } else {
                                    Modifier
                                },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(36.dp))
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 48.dp, end = 48.dp, bottom = 20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Libraries",
                        style = MaterialTheme.typography.displayMedium,
                    )
                    if (uiState.recentlyWatched.isEmpty()) {
                        HeaderActionRow(
                            activeServerLabel = uiState.activeServerLabel,
                            onServerSwitcherClick = { showServerSwitcherModal = true },
                            onSettingsClick = onSettingsClick,
                            serverSwitcherFocusRequester = serverSwitcherFocusRequester,
                            settingsFocusRequester = settingsFocusRequester,
                            firstContentFocusRequester = firstContentFocusRequester,
                            upTargetFocusRequester = if (hasUpdateBanner) updateNowFocusRequester else null,
                        )
                    }
                }

                val hasRecent = uiState.recentlyWatched.isNotEmpty()
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    modifier = if (!hasRecent) {
                        Modifier.focusProperties { up = serverSwitcherFocusRequester }
                    } else {
                        Modifier
                    },
                ) {
                    itemsIndexed(
                        items = uiState.libraries,
                        key = { _, library -> library.id },
                        contentType = { _, _ -> "library" },
                    ) { index, library ->
                        val cardModifier = if (!hasRecent && index == 0) {
                            Modifier
                                .size(width = 200.dp, height = 150.dp)
                                .focusRequester(firstContentFocusRequester)
                        } else {
                            Modifier.size(width = 200.dp, height = 150.dp)
                        }
                        LibraryCard(
                            library = library,
                            onLibraryClick = onLibraryClick,
                            modifier = cardModifier,
                        )
                    }
                }

                TvPrivacyPolicyFooter(
                    onOpenPrivacyPolicy = { showPrivacyPolicyModal = true },
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 36.dp),
                )
            }
        }

        if (showServerSwitcherModal) {
            TvServerSwitcherModal(
                servers = uiState.servers,
                onSelectServer = { serverId ->
                    showServerSwitcherModal = false
                    viewModel.switchServer(serverId)
                },
                onAddServer = {
                    showServerSwitcherModal = false
                    onAddServerClick()
                },
                onManageServers = {
                    showServerSwitcherModal = false
                    onSettingsClick()
                },
                onDismiss = {
                    showServerSwitcherModal = false
                },
            )
        }

        if (showPrivacyPolicyModal) {
            TvPrivacyPolicyModal(
                onDismiss = {
                    showPrivacyPolicyModal = false
                },
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvUpdateAvailableBanner(
    versionTag: String,
    updateNowFocusRequester: FocusRequester,
    updateLaterFocusRequester: FocusRequester,
    downTargetFocusRequester: FocusRequester,
    onUpdateClick: () -> Unit,
    onLaterClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF141E1B))
            .border(BorderStroke(1.dp, Color(0xFF4CAF50).copy(alpha = 0.45f)), RoundedCornerShape(12.dp))
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF4CAF50)),
            )
            Column {
                Text(
                    text = "Update available: $versionTag",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
                Text(
                    text = "Opens Google Play Store to install the latest version",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.LightGray,
                )
            }
        }

        Spacer(modifier = Modifier.width(16.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onUpdateClick,
                modifier = Modifier
                    .focusRequester(updateNowFocusRequester)
                    .focusProperties {
                        down = downTargetFocusRequester
                        right = updateLaterFocusRequester
                    },
            ) {
                Text("Update")
            }
            OutlinedButton(
                onClick = onLaterClick,
                modifier = Modifier
                    .focusRequester(updateLaterFocusRequester)
                    .focusProperties {
                        down = downTargetFocusRequester
                        left = updateNowFocusRequester
                    },
            ) {
                Text("Later")
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun HeaderActionRow(
    activeServerLabel: String,
    onServerSwitcherClick: () -> Unit,
    onSettingsClick: () -> Unit,
    serverSwitcherFocusRequester: FocusRequester,
    settingsFocusRequester: FocusRequester,
    firstContentFocusRequester: FocusRequester,
    upTargetFocusRequester: FocusRequester? = null,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ServerSwitcherHeaderButton(
            activeLabel = activeServerLabel,
            onClick = onServerSwitcherClick,
            modifier = Modifier
                .focusRequester(serverSwitcherFocusRequester)
                .focusProperties {
                    down = firstContentFocusRequester
                    right = settingsFocusRequester
                    if (upTargetFocusRequester != null) {
                        up = upTargetFocusRequester
                    }
                },
        )
        SettingsHeaderButton(
            onClick = onSettingsClick,
            modifier = Modifier
                .focusRequester(settingsFocusRequester)
                .focusProperties {
                    down = firstContentFocusRequester
                    left = serverSwitcherFocusRequester
                    if (upTargetFocusRequester != null) {
                        up = upTargetFocusRequester
                    }
                },
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ServerSwitcherHeaderButton(
    activeLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier.widthIn(max = 260.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(Color(0xFF4CAF50)),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = activeLabel,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
            imageVector = Icons.Default.ArrowDropDown,
            contentDescription = "Switch server",
            modifier = Modifier.size(18.dp),
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvServerSwitcherModal(
    servers: List<ServerChipUiModel>,
    onSelectServer: (String) -> Unit,
    onAddServer: () -> Unit,
    onManageServers: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    val itemFocusRequesters = remember(servers.size) {
        List(servers.size.coerceAtLeast(1)) { FocusRequester() }
    }
    val addFocusRequester = remember { FocusRequester() }

    LaunchedEffect(servers) {
        yield()
        try {
            if (servers.isNotEmpty()) {
                val activeIdx = servers.indexOfFirst { it.isActive }.coerceAtLeast(0)
                itemFocusRequesters[activeIdx].requestFocus()
            } else {
                addFocusRequester.requestFocus()
            }
        } catch (_: Exception) {
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.78f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .onPreviewKeyEvent { event ->
                val code = event.nativeKeyEvent.keyCode
                code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
            },
    ) {
        Column(
            modifier = Modifier
                .width(460.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF161616))
                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)), RoundedCornerShape(16.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Select Server",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(
                    items = servers,
                    key = { _, srv -> srv.id },
                ) { index, srv ->
                    Button(
                        onClick = { onSelectServer(srv.id) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(itemFocusRequesters[index]),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = srv.label,
                                    fontWeight = if (srv.isActive) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = srv.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (srv.isActive) {
                                Spacer(modifier = Modifier.width(12.dp))
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Active",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.15f))

            Button(
                onClick = onAddServer,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(addFocusRequester),
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Add Server")
            }

            Button(
                onClick = onManageServers,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Manage Servers…")
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LibraryCard(
    library: Library,
    onLibraryClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        onClick = { onLibraryClick(library.id) },
        modifier = modifier,
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(text = library.name, style = MaterialTheme.typography.headlineSmall)
                Text(text = library.type, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SettingsHeaderButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
    ) {
        Icon(
            imageVector = Icons.Default.Settings,
            contentDescription = "Settings",
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text("Settings")
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun RecentlyWatchedCard(
    item: RecentlyWatchedUiModel,
    onItemClick: (id: Int, type: String, showId: Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.width(124.dp),
    ) {
        Card(
            onClick = { onItemClick(item.id, item.type, item.showId) },
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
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
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(6.dp),
                        )
                    }
                }

                // Progress Bar at the bottom of the poster
                if (item.progressPercent > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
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
        }
        Spacer(modifier = Modifier.height(6.dp))
        val primaryTitle = item.showTitle ?: item.title
        Text(
            text = primaryTitle,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (item.type == "episode") {
            val subtitle = if (item.season != null && item.episode != null) {
                "S${item.season}:E${item.episode} - ${item.title}"
            } else {
                item.title
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = Color.LightGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
