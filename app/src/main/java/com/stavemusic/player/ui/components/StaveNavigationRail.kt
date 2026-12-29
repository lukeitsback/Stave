package com.stavemusic.player.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.stavemusic.player.ui.navigation.StaveRoutes
import com.stavemusic.player.ui.theme.StaveHairline
import com.stavemusic.player.ui.theme.StaveTheme
import com.stavemusic.player.ui.util.rememberAvatarImageModel

data class StaveRailDestination(
    val route: String,
    val title: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

@Composable
fun StaveNavigationRail(
    currentRoute: String?,
    onNavigate: (String) -> Unit,
    userProfileName: String? = null,
    userAvatarUrl: String? = null,
    isProUser: Boolean = false,
    modifier: Modifier = Modifier
) {
    val destinations = listOf(
        StaveRailDestination(StaveRoutes.HOME, "Home", Icons.Filled.Home, Icons.Outlined.Home),
        StaveRailDestination(StaveRoutes.SEARCH, "Cerca", Icons.Filled.Search, Icons.Outlined.Search),
        StaveRailDestination(StaveRoutes.LIBRARY, "Libreria", Icons.Filled.LibraryMusic, Icons.Outlined.LibraryMusic),
        StaveRailDestination(StaveRoutes.LIKED_SONGS, "Preferiti", Icons.Filled.Favorite, Icons.Outlined.FavoriteBorder),
        StaveRailDestination(StaveRoutes.PARTY, "Party", Icons.Filled.Groups, Icons.Outlined.Groups),
        StaveRailDestination(StaveRoutes.SETTINGS, "Impostazioni", Icons.Filled.Settings, Icons.Outlined.Settings)
    )

    val colors = StaveTheme.colors
    val context = LocalContext.current
    val railBackground = colors.dockBackground
    val railShape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp)
    val selectedColor = colors.accentPrimary
    val unselectedColor = colors.textSecondary

    NavigationRail(
        modifier = modifier
            .fillMaxHeight()
            .width(88.dp)
            .clip(railShape)
            .background(railBackground)
            .border(
                width = StaveHairline.Width,
                color = colors.hairline,
                shape = railShape
            ),
        containerColor = Color.Transparent,
        contentColor = colors.textPrimary,
        header = {
            Column(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 4.dp)
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Torna alla Home",
                        onClick = { onNavigate(StaveRoutes.HOME) }
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription = "Stave, torna alla Home"
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                StaveIcon(
                    size = 32.dp
                )
                Spacer(modifier = Modifier.height(4.dp))
                StaveWordmark(
                    fontSize = 11.sp,
                    letterSpacing = (-0.2).sp,
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
        }
    ) {
        Column(
            modifier = Modifier.fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Main destinations list (scrollable so landscape / split-screen never clips items)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                destinations.forEach { item ->
                    val isSelected = currentRoute == item.route
                    NavigationRailItem(
                        selected = isSelected,
                        onClick = { onNavigate(item.route) },
                        icon = {
                            Icon(
                                imageVector = if (isSelected) item.selectedIcon else item.unselectedIcon,
                                contentDescription = item.title,
                                modifier = Modifier.size(24.dp)
                            )
                        },
                        label = {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                )
                            )
                        },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = selectedColor,
                            selectedTextColor = selectedColor,
                            unselectedIconColor = unselectedColor,
                            unselectedTextColor = unselectedColor,
                            indicatorColor = Color.Transparent
                        ),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }
            }

            // Footer: User Profile Avatar + Pro Badge
            Column(
                modifier = Modifier
                    .padding(bottom = 16.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onNavigate(StaveRoutes.PROFILE) }
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    val avatarModel = rememberAvatarImageModel(userAvatarUrl)
                    if (avatarModel != null) {
                        val avatarRequest = remember(context, avatarModel) {
                            ImageRequest.Builder(context)
                                .data(avatarModel)
                                .size(114, 114)
                                .crossfade(true)
                                .build()
                        }
                        AsyncImage(
                            model = avatarRequest,
                            contentDescription = "Avatar",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = "Profilo",
                            tint = StaveTheme.colors.textSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                if (isProUser) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = StaveTheme.colors.accentPrimary,
                        border = androidx.compose.foundation.BorderStroke(
                            StaveHairline.Width,
                            StaveTheme.colors.hairlineStrong
                        )
                    ) {
                        Text(
                            text = "PRO",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                            color = StaveTheme.colors.onAccentPrimary,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Preview(
    name = "Dark",
    showBackground = true,
    widthDp = 120,
    heightDp = 640,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Preview(
    name = "Light",
    showBackground = true,
    widthDp = 120,
    heightDp = 640,
    uiMode = Configuration.UI_MODE_NIGHT_NO
)
@Composable
internal fun StaveNavigationRailPreview() {
    StaveTheme(darkTheme = isSystemInDarkTheme()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(StaveTheme.colors.background)
        ) {
            StaveNavigationRail(
                currentRoute = StaveRoutes.LIBRARY,
                onNavigate = {},
                userProfileName = "Luca",
                isProUser = true
            )
        }
    }
}
