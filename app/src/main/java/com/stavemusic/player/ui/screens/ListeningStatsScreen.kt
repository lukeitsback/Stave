package com.stavemusic.player.ui.screens

import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.model.DailyListeningStat
import com.stavemusic.player.model.ListeningStatsSnapshot
import com.stavemusic.player.model.Track
import com.stavemusic.player.model.TrackListeningStat
import com.stavemusic.player.model.highResCoverUrl
import com.stavemusic.player.ui.components.StaveEmptyState
import com.stavemusic.player.ui.components.StaveSectionHeader
import com.stavemusic.player.ui.components.StaveTopBarCircleButton
import com.stavemusic.player.ui.components.StaveTrackRow
import com.stavemusic.player.ui.components.TrackRowLeading
import com.stavemusic.player.ui.theme.StaveHairlineDivider
import com.stavemusic.player.ui.util.formatCompactMinutesLabel
import com.stavemusic.player.ui.util.formatItalianCount
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.theme.TabularNumericStyle
import com.stavemusic.player.ui.theme.TabularTrackNumberStyle
import com.stavemusic.player.ui.theme.hairlineBorder
import com.stavemusic.player.ui.theme.smokeGlass
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

private val STATS_DATE_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
}
private val DAY_LABEL_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("EEE", Locale.ITALIAN)
}

@Composable
fun ListeningStatsScreen(
    stats: ListeningStatsSnapshot,
    onBackClick: () -> Unit,
    onTrackSelect: (Track) -> Unit,
    currentTrackId: String? = null,
    isPlaying: Boolean = false
) {
    val colors = StaveTheme.colors
    val last7Days = remember(stats) { stats.periodTotals(7) }
    val last30Days = remember(stats) { stats.periodTotals(30) }
    val topTracks = remember(stats) {
        // Solo riproduzioni qualificate: le tracce "avviate" con playCount=0 non devono
        // popolare la Top 10 né impedire lo stato vuoto del Replay.
        stats.tracks.values
            .filter { it.playCount > 0 }
            .sortedWith(
                compareByDescending<TrackListeningStat> { it.playCount }
                    .thenByDescending { it.listenedSeconds }
            )
            .take(10)
    }
    val topArtists = remember(stats) {
        stats.tracks.values
            .filter { it.playCount > 0 }
            .groupBy { it.track.artist.ifBlank { "Artista sconosciuto" } }
            .mapValues { (_, values) -> values.sumOf { it.playCount } }
            .entries
            .filter { it.value > 0 }
            .sortedByDescending { it.value }
            .take(5)
    }

    val heroTrackStat = topTracks.firstOrNull()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(bottom = 32.dp)
    ) {
        // 1. Top Bar + Apple Music Replay-style Large Title
        item(key = "stats_header", contentType = "stats_header") {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                    StaveTopBarCircleButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Indietro",
                        onClick = onBackClick
                    )
                }
                Text(
                    text = "Replay",
                    style = MaterialTheme.typography.displayLarge,
                    color = colors.textHero,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Le tue abitudini e i brani più ascoltati su Stave",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                Spacer(modifier = Modifier.height(20.dp))
            }
        }

        // 2. Hero #1 Track Card
        if (heroTrackStat != null && heroTrackStat.playCount > 0) {
            item(key = "stats_hero_track", contentType = "stats_hero_track") {
                TopTrackHeroCard(
                    stat = heroTrackStat,
                    onClick = { onTrackSelect(heroTrackStat.track) }
                )
                Spacer(Modifier.height(16.dp))
            }
        }

        // 3. 2x2 Hero Metrics Grid
        item(key = "stats_metrics_grid", contentType = "stats_metrics_grid") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ReplayMetricCard(
                    value = formatListeningTime(stats.totalListeningSeconds),
                    label = "Tempo di ascolto",
                    icon = Icons.Default.Headphones,
                    modifier = Modifier.weight(1f)
                )
                ReplayMetricCard(
                    value = stats.totalPlays.toString(),
                    label = "Brani completati",
                    icon = Icons.Default.MusicNote,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ReplayMetricCard(
                    value = formatListeningTime(last7Days.seconds),
                    label = "Ultimi 7 giorni",
                    icon = Icons.Default.BarChart,
                    modifier = Modifier.weight(1f)
                )
                ReplayMetricCard(
                    value = formatListeningTime(last30Days.seconds),
                    label = "Ultimi 30 giorni",
                    icon = Icons.AutoMirrored.Filled.TrendingUp,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(20.dp))
        }

        // 4. Monochrome Weekly Distribution Chart
        item(key = "stats_weekly_chart", contentType = "stats_weekly_chart") {
            WeeklyListeningBarChart(stats = stats)
            Spacer(Modifier.height(24.dp))
        }

        // 5. Empty State or Top Artists + Top 10 Tracks
        if (stats.totalPlays == 0 && topTracks.isEmpty()) {
            item(key = "stats_empty", contentType = "stats_empty") {
                StaveEmptyState(
                    title = "Nessuna statistica disponibile",
                    message = "Ascolta un brano per almeno 30 secondi per iniziare a comporre il tuo Replay.",
                    icon = Icons.Default.Headphones
                )
            }
        } else {
            if (topArtists.isNotEmpty()) {
                item(key = "stats_artists_header", contentType = "stats_section_header") {
                    StaveSectionHeader(
                        title = "Artisti più ascoltati",
                        subtitle = "Distribuzione per riproduzioni"
                    )
                    Spacer(Modifier.height(4.dp))
                }
                val maxArtistPlays = (topArtists.maxOfOrNull { it.value } ?: 1).coerceAtLeast(1)
                itemsIndexed(
                    items = topArtists,
                    key = { index, entry -> "stats_artist_${entry.key}_$index" },
                    contentType = { _, _ -> "stats_top_artist" }
                ) { index, artist ->
                    ArtistDistributionRow(
                        rank = index + 1,
                        artistName = artist.key,
                        playCount = artist.value,
                        proportion = artist.value.toFloat() / maxArtistPlays.toFloat(),
                        showDivider = index < topArtists.lastIndex
                    )
                }
                item(key = "stats_artists_spacer", contentType = "stats_spacer") {
                    Spacer(Modifier.height(24.dp))
                }
            }

            if (topTracks.isNotEmpty()) {
                item(key = "stats_tracks_header", contentType = "stats_section_header") {
                    StaveSectionHeader(
                        title = "La tua Top 10",
                        subtitle = "I brani che hai ascoltato di più"
                    )
                    Spacer(Modifier.height(4.dp))
                }
                itemsIndexed(
                    items = topTracks,
                    key = { index, item -> "stats_track_${item.track.id}_$index" },
                    contentType = { _, _ -> "stats_top_track" }
                ) { index, item ->
                    val isCurrent = currentTrackId == item.track.id
                    val playsLabel = formatItalianCount(item.playCount, "ascolto", "ascolti")
                    StaveTrackRow(
                        title = item.track.title,
                        subtitle = "#${index + 1} · ${item.track.artist} · $playsLabel",
                        leading = TrackRowLeading.Artwork(item.track.highResCoverUrl),
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && isPlaying,
                        onClick = { onTrackSelect(item.track) },
                        showDivider = index < topTracks.lastIndex
                    )
                }
            }
        }
    }
}

@Composable
private fun TopTrackHeroCard(
    stat: TrackListeningStat,
    onClick: () -> Unit
) {
    val colors = StaveTheme.colors
    val context = LocalContext.current
    val coverUrl = stat.track.highResCoverUrl

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .smokeGlass(cornerRadiusDp = 14.dp, isFloating = false, elevation = 0.dp)
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Text(
            text = "BRANO #1 PIÙ ASCOLTATO",
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary
        )

        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceSmokeElevated)
                    .hairlineBorder(cornerRadiusDp = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                if (coverUrl.isNotBlank()) {
                    val imageRequest = remember(context, coverUrl) {
                        ImageRequest.Builder(context)
                            .data(coverUrl)
                            .size(192, 192)
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = stat.track.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stat.track.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textHero,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stat.track.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))

                val detailText = buildString {
                    append(formatItalianCount(stat.playCount, "ascolto", "ascolti"))
                    if (stat.listenedSeconds > 0) {
                        append(" · ")
                        append(formatListeningTime(stat.listenedSeconds))
                    }
                }
                Text(
                    text = detailText,
                    style = TabularNumericStyle.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.width(12.dp))

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colors.accentPrimary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Riproduci",
                    tint = colors.onAccentPrimary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
private fun ReplayMetricCard(
    value: String,
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    val colors = StaveTheme.colors
    Column(
        modifier = modifier
            .smokeGlass(cornerRadiusDp = 14.dp, isFloating = false, elevation = 0.dp)
            .padding(16.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceSmokeElevated)
                .hairlineBorder(cornerRadiusDp = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = colors.accentPrimary,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = value,
            style = TabularNumericStyle.copy(
                fontSize = MaterialTheme.typography.headlineMedium.fontSize,
                lineHeight = MaterialTheme.typography.headlineMedium.lineHeight,
                fontWeight = FontWeight.Bold
            ),
            color = colors.textHero,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ArtistDistributionRow(
    rank: Int,
    artistName: String,
    playCount: Int,
    proportion: Float,
    showDivider: Boolean
) {
    val colors = StaveTheme.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = rank.toString(),
                style = TabularTrackNumberStyle.copy(fontWeight = FontWeight.Bold),
                color = if (rank == 1) colors.accentPrimary else colors.textSecondary,
                modifier = Modifier.width(24.dp)
            )

            Spacer(Modifier.width(8.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = artistName,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = if (rank == 1) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = formatItalianCount(playCount, "ascolto", "ascolti"),
                        style = TabularNumericStyle,
                        color = colors.textSecondary
                    )
                }
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceSmokeElevated)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction = proportion.coerceIn(0.06f, 1f))
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(
                                if (rank == 1) colors.accentPrimary
                                else colors.textPrimary.copy(alpha = 0.65f)
                            )
                    )
                }
            }
        }
        if (showDivider) {
            StaveHairlineDivider(startIndent = 48.dp)
        }
    }
}

@Composable
private fun WeeklyListeningBarChart(stats: ListeningStatsSnapshot) {
    val colors = StaveTheme.colors
    val daysData = remember(stats) {
        val formatter = STATS_DATE_FORMAT.get() ?: SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val dayLabelFormatter = DAY_LABEL_FORMAT.get() ?: SimpleDateFormat("EEE", Locale.ITALIAN)
        val list = mutableListOf<Pair<String, Long>>()
        val cal = Calendar.getInstance()
        val now = System.currentTimeMillis()
        for (i in 6 downTo 0) {
            cal.timeInMillis = now
            cal.add(Calendar.DAY_OF_YEAR, -i)
            val key = formatter.format(cal.time)
            val label = dayLabelFormatter.format(cal.time).replaceFirstChar { it.uppercase() }
            val seconds = stats.days[key]?.listenedSeconds ?: 0L
            list.add(label to seconds)
        }
        list
    }

    val maxSeconds = (daysData.maxOfOrNull { it.second } ?: 0L).coerceAtLeast(60L)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .smokeGlass(cornerRadiusDp = 14.dp, isFloating = false, elevation = 0.dp)
            .padding(16.dp)
    ) {
        Text(
            text = "Attività ultimi 7 giorni",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = colors.textHero
        )
        Text(
            text = "Minuti di ascolto giornalieri",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
        )
        Spacer(Modifier.height(16.dp))

        val density = LocalDensity.current
        val maxBarHeightPx = with(density) { 80.dp.toPx() }
        val topCornerPx = with(density) { 6.dp.toPx() }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 128.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            daysData.forEach { (label, seconds) ->
                val fraction = (seconds.toFloat() / maxSeconds.toFloat()).coerceIn(0.08f, 1f)
                val animatedHeightFractionState = animateFloatAsState(
                    targetValue = fraction,
                    animationSpec = tween(500),
                    label = "bar_height_$label"
                )
                val hasActivity = seconds > 0L
                val barColor = if (hasActivity) colors.accentPrimary else colors.surfaceSmokeElevated

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = formatCompactMinutesLabel(seconds),
                        style = TabularNumericStyle.copy(
                            fontSize = MaterialTheme.typography.labelSmall.fontSize,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = colors.textPrimary,
                        maxLines = 1,
                        modifier = Modifier.graphicsLayer {
                            translationY = (1f - animatedHeightFractionState.value) * maxBarHeightPx
                        }
                    )
                    Spacer(Modifier.height(4.dp))
                    Spacer(
                        modifier = Modifier
                            .width(20.dp)
                            .height(80.dp)
                            .drawBehind {
                                val barHeight = (size.height * animatedHeightFractionState.value)
                                    .coerceIn(0f, size.height)
                                if (barHeight > 0f) {
                                    val topY = size.height - barHeight
                                    val radius = topCornerPx.coerceAtMost(barHeight)
                                    drawRoundRect(
                                        color = barColor,
                                        topLeft = Offset(0f, topY),
                                        size = Size(size.width, barHeight),
                                        cornerRadius = CornerRadius(radius, radius)
                                    )
                                    val bottomCap = topCornerPx.coerceAtMost(barHeight * 0.5f)
                                    if (bottomCap > 0f) {
                                        drawRect(
                                            color = barColor,
                                            topLeft = Offset(0f, size.height - bottomCap),
                                            size = Size(size.width, bottomCap)
                                        )
                                    }
                                }
                            }
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasActivity) colors.textPrimary else colors.textTertiary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private data class PeriodTotals(val seconds: Long, val plays: Int)

private fun ListeningStatsSnapshot.periodTotals(
    dayCount: Int,
    formatter: SimpleDateFormat = STATS_DATE_FORMAT.get() ?: SimpleDateFormat("yyyy-MM-dd", Locale.US),
): PeriodTotals {
    val keys = buildSet {
        val calendar = Calendar.getInstance()
        val now = System.currentTimeMillis()
        repeat(dayCount) { i ->
            calendar.timeInMillis = now
            calendar.add(Calendar.DAY_OF_YEAR, -i)
            add(formatter.format(calendar.time))
        }
    }
    val selected = this.days.filterKeys(keys::contains).values
    return PeriodTotals(
        seconds = selected.sumOf { it.listenedSeconds },
        plays = selected.sumOf { it.playCount },
    )
}

private fun formatListeningTime(seconds: Long): String {
    val minutes = seconds / 60L
    return if (minutes < 60L) {
        "$minutes min"
    } else {
        val hours = minutes / 60L
        val remainingMinutes = minutes % 60L
        if (remainingMinutes == 0L) "$hours h" else "$hours h $remainingMinutes m"
    }
}

@Preview(
    name = "Dark",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Light",
    showBackground = true,
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun ListeningStatsScreenPreview() {
    val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val cal = Calendar.getInstance()
    val now = System.currentTimeMillis()
    val sampleDays = buildMap {
        val minutesPerDay = listOf(18L, 42L, 25L, 64L, 30L, 55L, 48L)
        for (i in 6 downTo 0) {
            cal.timeInMillis = now
            cal.add(Calendar.DAY_OF_YEAR, -i)
            val dayKey = formatter.format(cal.time)
            val mins = minutesPerDay[6 - i]
            put(dayKey, DailyListeningStat(day = dayKey, listenedSeconds = mins * 60L, playCount = (mins / 4).toInt()))
        }
    }
    val t1 = Track(id = "s1", title = "Midnight Telemetry", artist = "Monolith Ensemble", durationSeconds = 224)
    val t2 = Track(id = "s2", title = "Silver Horizon", artist = "Klangwerk", durationSeconds = 198)
    val t3 = Track(id = "s3", title = "Concrete Studies", artist = "Vespera", durationSeconds = 240)
    val snapshot = ListeningStatsSnapshot(
        totalListeningSeconds = 16_920L,
        totalPlays = 84,
        tracks = mapOf(
            t1.id to TrackListeningStat(track = t1, playCount = 34, listenedSeconds = 7_616L),
            t2.id to TrackListeningStat(track = t2, playCount = 26, listenedSeconds = 5_148L),
            t3.id to TrackListeningStat(track = t3, playCount = 18, listenedSeconds = 4_156L)
        ),
        days = sampleDays
    )

    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        ListeningStatsScreen(
            stats = snapshot,
            onBackClick = {},
            onTrackSelect = {},
            currentTrackId = "s1",
            isPlaying = true
        )
    }
}

@Preview(
    name = "Compact13xDark",
    showBackground = true,
    widthDp = 360,
    heightDp = 800,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Compact13xLight",
    showBackground = true,
    widthDp = 360,
    heightDp = 800,
    fontScale = 1.3f,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun ListeningStatsCompact13xPreview() {
    ListeningStatsScreenPreview()
}
