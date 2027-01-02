package com.rus9n.sratim.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.rus9n.sratim.core.playback.WatchState
import com.rus9n.sratim.core.viewmodel.MovieDetailViewModel

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun MovieDetailScreen(
    viewModel: MovieDetailViewModel,
    onPlayClick: (movieId: Int, startFromBeginning: Boolean) -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val scrollState = rememberScrollState()

    Box(modifier = Modifier.fillMaxSize()) {
        if (uiState.isLoading) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        } else if (uiState.error != null) {
            Text(
                text = uiState.error!!,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.Center)
            )
        } else if (uiState.movie != null) {
            val movie = uiState.movie!!

            // Backdrop with cached horizontal vignette drawn on the same RenderNode
            AsyncImage(
                model = movie.backdropUrl,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val gradient = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.92f),
                                Color.Black.copy(alpha = 0.50f),
                                Color.Black.copy(alpha = 0.30f)
                            ),
                            startX = 0f,
                            endX = size.width
                        )
                        onDrawWithContent {
                            drawContent()
                            drawRect(gradient)
                        }
                    },
                contentScale = ContentScale.Crop
            )

            // Content
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 56.dp, vertical = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // High-res Poster
                AsyncImage(
                    model = movie.posterUrl,
                    contentDescription = movie.title,
                    modifier = Modifier
                        .fillMaxHeight(0.8f)
                        .aspectRatio(2f / 3f)
                        .background(Color.DarkGray),
                    contentScale = ContentScale.Crop
                )

                Spacer(modifier = Modifier.width(56.dp))

                // Metadata
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .weight(1f)
                ) {
                    Text(
                        text = movie.title,
                        style = MaterialTheme.typography.displayMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (movie.releaseDate.isNotBlank()) {
                            Text(
                                text = "Released: ${movie.releaseDate}",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.LightGray
                            )
                        }
                        if (movie.watchState == WatchState.WATCHED) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0x334CAF50))
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "Watched",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color(0xFF81C784),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    if (movie.watchState == WatchState.IN_PROGRESS && movie.progressPercent > 0f) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Box(
                            modifier = Modifier
                                .width(340.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color.White.copy(alpha = 0.22f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth((movie.progressPercent / 100f).coerceIn(0.02f, 1f))
                                    .background(Color(0xFFE50914))
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    if (movie.watchState == WatchState.IN_PROGRESS) {
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Button(onClick = { onPlayClick(movie.id, false) }) {
                                Text(text = "Resume ${movie.resumeLabel ?: ""}".trim())
                            }
                            OutlinedButton(onClick = { onPlayClick(movie.id, true) }) {
                                Text(text = "Play from start")
                            }
                        }
                    } else {
                        Button(
                            onClick = { onPlayClick(movie.id, false) },
                            modifier = Modifier.width(200.dp)
                        ) {
                            Text(text = "Play")
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    // Scrollable Overview
                    Box(modifier = Modifier.weight(1f)) {
                        Text(
                            text = movie.overview,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.verticalScroll(scrollState)
                        )
                    }
                }
            }
        }
    }
}
