package com.rus9n.sratim.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.*
import coil.compose.AsyncImage
import com.rus9n.sratim.core.playback.WatchState
import com.rus9n.sratim.core.viewmodel.EpisodeUiModel
import com.rus9n.sratim.core.viewmodel.ShowDetailViewModel

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ShowDetailScreen(
    viewModel: ShowDetailViewModel,
    onEpisodeClick: (episodeId: Int, startFromBeginning: Boolean) -> Unit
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

    val seasonListState = rememberLazyListState()
    val episodeListState = rememberLazyListState()

    LaunchedEffect(seasons, selectedSeason) {
        if (selectedSeason != null) {
            val idx = seasons.indexOf(selectedSeason)
            if (idx >= 0) {
                seasonListState.scrollToItem(idx)
            }
        }
    }

    val targetEpisodeId = uiState.scrollToEpisodeId
    LaunchedEffect(episodes, targetEpisodeId) {
        if (targetEpisodeId != null && episodes.isNotEmpty()) {
            val idx = episodes.indexOfFirst { it.id == targetEpisodeId }
            if (idx >= 0) {
                episodeListState.scrollToItem(idx)
            }
            viewModel.consumeScrollToEpisode()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (uiState.isLoading) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        } else if (uiState.error != null) {
            Text(
                text = uiState.error!!,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.Center)
            )
        } else if (show != null) {
            // Backdrop with cached vertical gradient drawn on the same RenderNode
            AsyncImage(
                model = show.backdropUrl,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val gradient = Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.50f),
                                Color.Black.copy(alpha = 0.90f)
                            ),
                            startY = 0f,
                            endY = size.height
                        )
                        onDrawWithContent {
                            drawContent()
                            drawRect(gradient)
                        }
                    },
                contentScale = ContentScale.Crop
            )

            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                // Header Row
                Row(
                    modifier = Modifier
                        .padding(start = 56.dp, end = 56.dp, top = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AsyncImage(
                        model = show.posterUrl,
                        contentDescription = show.title,
                        modifier = Modifier
                            .height(150.dp)
                            .aspectRatio(2f / 3f)
                            .background(Color.DarkGray),
                        contentScale = ContentScale.Crop
                    )
                    Spacer(modifier = Modifier.width(24.dp))
                    Column {
                        Text(
                            text = show.title,
                            style = MaterialTheme.typography.displayMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = show.overview,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth(0.7f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                // Season Selector
                LazyRow(
                    state = seasonListState,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(start = 56.dp, end = 56.dp, top = 12.dp, bottom = 12.dp)
                ) {
                    items(
                        items = seasons,
                        key = { it },
                        contentType = { "season_chip" }
                    ) { season ->
                        FilterChip(
                            selected = selectedSeason == season,
                            onClick = { viewModel.selectSeason(season) }
                        ) {
                            Text("Season $season")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Episode List
                LazyColumn(
                    state = episodeListState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(start = 56.dp, end = 56.dp, top = 16.dp, bottom = 48.dp)
                ) {
                    items(
                        items = episodes,
                        key = { it.id },
                        contentType = { "episode" }
                    ) { episode ->
                        EpisodeRow(
                            episode = episode,
                            onEpisodeClick = onEpisodeClick
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun EpisodeRow(
    episode: EpisodeUiModel,
    onEpisodeClick: (episodeId: Int, startFromBeginning: Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            onClick = { onEpisodeClick(episode.id, false) },
            modifier = Modifier.weight(1f)
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(160.dp)
                        .aspectRatio(16f / 9f)
                        .background(Color.DarkGray)
                ) {
                    AsyncImage(
                        model = episode.stillUrl,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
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
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Episode ${episode.episode}: ${episode.title}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        when (episode.watchState) {
                            WatchState.WATCHED -> {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0x334CAF50))
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "Watched",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF81C784),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            WatchState.IN_PROGRESS -> {
                                episode.resumeLabel?.let { label ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0x33E50914))
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "Resume $label",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFFFF8A80),
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                            WatchState.UNWATCHED -> Unit
                        }
                    }
                    Text(
                        text = episode.overview,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (episode.watchState == WatchState.IN_PROGRESS) {
            OutlinedButton(
                onClick = { onEpisodeClick(episode.id, true) }
            ) {
                Text(text = "Start over")
            }
        }
    }
}
