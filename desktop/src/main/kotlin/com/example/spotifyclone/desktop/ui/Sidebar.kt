package com.example.spotifyclone.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.spotifyclone.desktop.ui.theme.*
import com.example.spotifyclone.desktop.ui.viewmodel.Page
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel

@Composable
fun Sidebar(
    viewModel: SonoraViewModel,
    currentPage: Page,
    onNavigate: (Page) -> Unit
) {
    val playlists by viewModel.userPlaylists.collectAsState()

    Column(
        modifier = Modifier
            .width(260.dp)
            .fillMaxHeight()
            .background(Color(0xFF0D0F0F))
            .border(width = 1.dp, color = Color.White.copy(alpha = 0.05f))
            .padding(vertical = 20.dp, horizontal = 16.dp)
    ) {
        // Brand Header with Minimalist Sonora Soundwave Logo & VIP Badge
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                androidx.compose.foundation.Canvas(modifier = Modifier.size(20.dp)) {
                    val w = size.width
                    val h = size.height
                    val barWidth = w * 0.14f
                    val gap = w * 0.12f
                    val startX = (w - (4 * barWidth + 3 * gap)) / 2f
                    val heights = listOf(0.40f, 0.95f, 0.65f, 0.35f)
                    heights.forEachIndexed { i, frac ->
                        val barH = h * frac
                        val x = startX + i * (barWidth + gap)
                        val y = (h - barH) / 2f
                        drawRoundRect(
                            color = Color.White,
                            topLeft = androidx.compose.ui.geometry.Offset(x, y),
                            size = androidx.compose.ui.geometry.Size(barWidth, barH),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f, barWidth / 2f)
                        )
                    }
                }
                Text(
                    text = "SONORA",
                    style = androidx.compose.ui.text.TextStyle(
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 18.sp,
                        letterSpacing = 3.sp,
                        color = Color.White
                    )
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Surface(
                color = SonicProPurpleContainer.copy(alpha = 0.7f),
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = "VIP",
                    color = SonicProPurple,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Main Navigation Items
        SidebarItem(
            icon = Icons.Default.Home,
            label = "Home",
            isSelected = currentPage is Page.Home,
            onClick = { onNavigate(Page.Home) }
        )
        SidebarItem(
            icon = Icons.Default.Search,
            label = "Cerca",
            isSelected = currentPage is Page.Search,
            onClick = { onNavigate(Page.Search) }
        )
        SidebarItem(
            icon = Icons.Default.LibraryMusic,
            label = "La Tua Libreria",
            isSelected = currentPage is Page.Library,
            onClick = { onNavigate(Page.Library) }
        )
        SidebarItem(
            icon = Icons.Default.Groups,
            label = "Sonora Party",
            isSelected = currentPage is Page.Party,
            onClick = { onNavigate(Page.Party) }
        )
        SidebarItem(
            icon = Icons.Default.Mic,
            label = "Testi Sincronizzati",
            isSelected = currentPage is Page.Lyrics,
            onClick = { onNavigate(Page.Lyrics) }
        )
        SidebarItem(
            icon = Icons.Default.BarChart,
            label = "Sonora Wrapped",
            isSelected = currentPage is Page.Wrapped,
            onClick = { onNavigate(Page.Wrapped) }
        )
        SidebarItem(
            icon = Icons.Default.Settings,
            label = "Impostazioni",
            isSelected = currentPage is Page.Settings,
            onClick = { onNavigate(Page.Settings) }
        )

        Spacer(modifier = Modifier.height(16.dp))
        Divider(color = Color.White.copy(alpha = 0.08f), thickness = 1.dp)
        Spacer(modifier = Modifier.height(16.dp))

        // Quick Playlist actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "PLAYLIST",
                color = Color(0xFF869585),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            IconButton(
                onClick = { viewModel.openCreatePlaylistDialog() },
                modifier = Modifier.size(24.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = "Nuova Playlist", tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Playlists List
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(playlists.keys.toList()) { name ->
                val isSelected = currentPage is Page.PlaylistDetail && currentPage.playlistName == name
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSelected) SurfaceContainerHighDark else Color.Transparent)
                        .clickable { onNavigate(Page.PlaylistDetail(name)) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.QueueMusic,
                        contentDescription = null,
                        tint = if (isSelected) SpotifyGreen else Color(0xFFA0A0A0),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = name,
                        color = if (isSelected) Color.White else Color(0xFFA0A0A0),
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Footer version info
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(8.dp).clip(CircleShape).background(SpotifyGreen)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Sonora Desktop v1.1.0 HD",
                fontSize = 11.sp,
                color = Color(0xFF6B7280),
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun SidebarItem(
    icon: ImageVector,
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) SpotifyGreen.copy(alpha = 0.15f) else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (isSelected) SpotifyGreen else Color(0xFFA0A0A0),
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            color = if (isSelected) Color.White else Color(0xFFA0A0A0),
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
            fontSize = 14.sp
        )
    }
}
