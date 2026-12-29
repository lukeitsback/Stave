import sys
import re

# Fix Main.kt
main_path = 'desktop/src/main/kotlin/com/example/spotifyclone/desktop/Main.kt'
with open(main_path, 'r', encoding='utf-8') as f:
    content = f.read()

# Add missing imports
if 'collectAsState' not in content:
    content = content.replace(
        'import androidx.compose.runtime.getValue',
        'import androidx.compose.runtime.collectAsState\nimport androidx.compose.runtime.getValue'
    )

if 'TextStyle' not in content:
    content = content.replace(
        'import androidx.compose.ui.graphics.Color',
        'import androidx.compose.ui.graphics.Color\nimport androidx.compose.ui.text.TextStyle\nimport androidx.compose.ui.text.font.FontWeight'
    )

if 'Typography' not in content:
    content = content.replace(
        'import androidx.compose.material3.lightColorScheme',
        'import androidx.compose.material3.Typography\nimport androidx.compose.material3.lightColorScheme'
    )

if 'Preview' not in content:
    content = content.replace(
        'import androidx.compose.ui.window.application',
        'import androidx.compose.ui.tooling.preview.Preview\nimport androidx.compose.ui.window.Window\nimport androidx.compose.ui.window.application'
    )

if 'ViewModel' not in content:
    content = content.replace(
        'import androidx.lifecycle.viewmodel.compose.viewModel',
        'import androidx.lifecycle.ViewModel\nimport androidx.lifecycle.viewmodel.compose.viewModel'
    )

# Add UI imports
ui_imports = '''import com.example.spotifyclone.desktop.ui.AlbumDetailView
import com.example.spotifyclone.desktop.ui.ArtistView
import com.example.spotifyclone.desktop.ui.HomeView
import com.example.spotifyclone.desktop.ui.LibraryView
import com.example.spotifyclone.desktop.ui.PartyView
import com.example.spotifyclone.desktop.ui.PlayerView
import com.example.spotifyclone.desktop.ui.PlaylistDetailView
import com.example.spotifyclone.desktop.ui.SearchView
import com.example.spotifyclone.desktop.ui.SettingsView
import com.example.spotifyclone.desktop.ui.WrappedView'''

if 'HomeView' not in content:
    content = content.replace(
        'import com.example.spotifyclone.desktop.ui.viewmodel.Page',
        ui_imports + '\nimport com.example.spotifyclone.desktop.ui.viewmodel.Page'
    )

# Fix currentPage to use collectAsState
content = content.replace(
    '        // Navigation based on ViewModel state\n        when (viewModel.currentPage.value) {',
    '        // Navigation based on ViewModel state\n        val currentPage by viewModel.currentPage.collectAsState()\n        when (currentPage) {'
)

# Fix DesktopPartyClient instantiation
content = content.replace(
    'partyClient = DesktopPartyClient()',
    'partyClient = DesktopPartyClient(playerEngine = DesktopPlayerEngine())'
)

# Add main() function if missing
if 'fun main()' not in content:
    content = content.rstrip() + '''

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Sonora Desktop",
        resizable = true
    ) {
        SonoraApp()
    }
}
'''

with open(main_path, 'w', encoding='utf-8') as f:
    f.write(content)

print('Main.kt fixed.')

# Fix PlayerView.kt
pv_path = 'desktop/src/main/kotlin/com/example/spotifyclone/desktop/ui/PlayerView.kt'
with open(pv_path, 'r', encoding='utf-8') as f:
    content = f.read()

if 'com.example.spotifyclone.desktop.model.DesktopTrack' not in content:
    content = content.replace(
        'import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel',
        'import com.example.spotifyclone.desktop.model.DesktopTrack\nimport com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel'
    )

content = content.replace(
    'val track by viewModel.partyTrack.collectAsState() // Using partyTrack as current track for simplicity',
    'val track by viewModel.currentTrack.collectAsState()'
)

with open(pv_path, 'w', encoding='utf-8') as f:
    f.write(content)

print('PlayerView.kt fixed.')

# Fix HomeView.kt
hv_path = 'desktop/src/main/kotlin/com/example/spotifyclone/desktop/ui/HomeView.kt'
with open(hv_path, 'r', encoding='utf-8') as f:
    content = f.read()

if 'com.example.spotifyclone.desktop.model.DesktopTrack' not in content:
    content = content.replace(
        'import com.example.spotifyclone.desktop.data.DesktopDataRepository',
        'import com.example.spotifyclone.desktop.data.DesktopDataRepository\nimport com.example.spotifyclone.desktop.model.DesktopTrack'
    )

with open(hv_path, 'w', encoding='utf-8') as f:
    f.write(content)

print('HomeView.kt fixed.')

# Fix DesktopPartyClient.kt
pc_path = 'desktop/src/main/kotlin/com/example/spotifyclone/desktop/party/DesktopPartyClient.kt'
with open(pc_path, 'r', encoding='utf-8') as f:
    content = f.read()

if 'fun leaveRoom()' not in content:
    content = content.replace(
        '    fun disconnect() {',
        '    fun leaveRoom() = disconnect()\n\n    fun disconnect() {'
    )

with open(pc_path, 'w', encoding='utf-8') as f:
    f.write(content)

print('DesktopPartyClient.kt fixed.')

# Fix DesktopDeezerService.kt
ds_path = 'desktop/src/main/kotlin/com/example/spotifyclone/desktop/network/DesktopDeezerService.kt'
with open(ds_path, 'r', encoding='utf-8') as f:
    content = f.read()

# Replace inline data classes with import
if 'com.example.spotifyclone.desktop.model' not in content:
    content = content.replace(
        'import java.util.concurrent.TimeUnit',
        'import com.example.spotifyclone.desktop.model.DesktopTrack\nimport com.example.spotifyclone.desktop.model.DesktopArtist\nimport com.example.spotifyclone.desktop.model.DesktopAlbum\nimport java.util.concurrent.TimeUnit'
    )
    # Remove inline data classes
    content = re.sub(r'data class DesktopArtist\([\s\S]*?\)\n\n', '', content)
    content = re.sub(r'data class DesktopAlbum\([\s\S]*?\)\n\n', '', content)
    # Also remove DesktopTrack if present inline (it might not be in this file)
    content = re.sub(r'data class DesktopTrack\([\s\S]*?\)\n\n', '', content)

with open(ds_path, 'w', encoding='utf-8') as f:
    f.write(content)

print('DesktopDeezerService.kt fixed.')

# Fix DesktopPartyModels.kt
pm_path = 'desktop/src/main/kotlin/com/example/spotifyclone/desktop/party/DesktopPartyModels.kt'
with open(pm_path, 'r', encoding='utf-8') as f:
    content = f.read()

if 'com.example.spotifyclone.desktop.model.DesktopTrack' not in content:
    content = content.replace(
        'import com.example.spotifyclone.desktop.player.DesktopTrack',
        'import com.example.spotifyclone.desktop.model.DesktopTrack'
    )

with open(pm_path, 'w', encoding='utf-8') as f:
    f.write(content)

print('DesktopPartyModels.kt fixed.')
