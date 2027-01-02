package com.rus9n.sratim.mobile.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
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
import com.rus9n.sratim.core.playback.WatchState
import com.rus9n.sratim.core.viewmodel.EpisodeUiModel
import com.rus9n.sratim.core.viewmodel.ShowDetailUiModel
import com.rus9n.sratim.core.viewmodel.ShowDetailViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShowDetailScreen(
    viewModel: ShowDetailViewModel,
    onEpisodeClick: (episodeId: Int, startFromBeginning: Boolean) -> Unit,
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val selectedSeason = uiState.selectedSeason

    val show = uiState.show
    val seasons = remember(show) {
        show?.seasons?.keys?.toList().orEmpty()
    }
    val episodes = remember(show, selectedSeason) {
        selectedSeason?.let { show?.seasons?.get(it) }.orEmpty()
    }

    val listState = rememberLazyListState()
    val targetEpisodeId = uiState.scrollToEpisodeId
    LaunchedEffect(episodes, targetEpisodeId, seasons.size) {
        if (targetEpisodeId != null && episodes.isNotEmpty()) {
            val idx = episodes.indexOfFirst { it.id == targetEpisodeId }
            if (idx >= 0) {
                val headerOffset = if (seasons.isNotEmpty()) 2 else 1
                listState.scrollToItem(idx + headerOffset)
            }
            viewModel.consumeScrollToEpisode()
        }
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = { Text(show?.title ?: "Show Details") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black,
                    scrolledContainerColor = Color.Black,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (uiState.isLoading) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else if (uiState.error != null) {
                Text(
                    text = uiState.error!!,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.Center).padding(16.dp)
                )
            } else if (show != null) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize()
                ) {
                    item(key = "header", contentType = "header") {
                        ShowHeader(show)
                    }

                    if (seasons.isNotEmpty()) {
                        item(key = "seasons", contentType = "seasons") {
                            SeasonSelector(
                                seasons = seasons,
                                selectedSeason = selectedSeason,
                                onSeasonSelected = { viewModel.selectSeason(it) }
                            )
                        }
                    }

                    items(
                        items = episodes,
                        key = { it.id },
                        contentType = { "episode" }
                    ) { episode ->
                        EpisodeItem(
                            episode = episode,
                            onEpisodeClick = onEpisodeClick
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ShowHeader(show: ShowDetailUiModel) {
    Column {
        AsyncImage(
            model = show.backdropUrl,
            contentDescription = null,
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp),
            contentScale = ContentScale.Crop
        )

        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                ElevatedCard(
                    modifier = Modifier
                        .width(100.dp)
                        .aspectRatio(2f / 3f)
                ) {
                    AsyncImage(
                        model = show.posterUrl,
                        contentDescription = show.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
                Spacer(modifier = Modifier.width(16.dp))
                Column {
                    Text(
                        text = show.title,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Show",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Overview",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = show.overview,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
fun SeasonSelector(
    seasons: List<Int>,
    selectedSeason: Int?,
    onSeasonSelected: (Int) -> Unit
) {
    val selectedIndex = remember(seasons, selectedSeason) {
        selectedSeason?.let { seasons.indexOf(it) }?.takeIf { it >= 0 } ?: 0
    }
    PrimaryScrollableTabRow(
        selectedTabIndex = selectedIndex,
        edgePadding = 16.dp,
        containerColor = Color.Black,
        divider = {}
    ) {
        seasons.forEach { season ->
            Tab(
                selected = selectedSeason == season,
                onClick = { onSeasonSelected(season) },
                text = { Text("Season $season") }
            )
        }
    }
}

@Composable
fun EpisodeItem(
    episode: EpisodeUiModel,
    onEpisodeClick: (episodeId: Int, startFromBeginning: Boolean) -> Unit
) {
    Card(
        onClick = { onEpisodeClick(episode.id, false) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .aspectRatio(16f / 9f)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    if (episode.stillUrl.isNotBlank()) {
                        AsyncImage(
                            model = episode.stillUrl,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.align(Alignment.Center).size(32.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                    }
                    if (episode.watchState == WatchState.IN_PROGRESS && episode.progressPercent > 0f) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .height(3.dp)
                                .background(Color.Black.copy(alpha = 0.55f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth((episode.progressPercent / 100f).coerceIn(0.02f, 1f))
                                    .background(Color(0xFFE50914))
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "${episode.episode}. ${episode.title}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (episode.watchState == WatchState.WATCHED) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0x334CAF50))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "Watched",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF81C784),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    Text(
                        text = episode.overview,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = "Play",
                    modifier = Modifier.padding(8.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            if (episode.watchState == WatchState.IN_PROGRESS) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = { onEpisodeClick(episode.id, false) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "Resume ${episode.resumeLabel ?: ""}".trim(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = { onEpisodeClick(episode.id, true) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "Start over",
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
