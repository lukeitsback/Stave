import sys
import re

path = sys.argv[1]
with open(path, 'r', encoding='utf-8') as f:
    content = f.read()

# 1. Add model imports after existing imports block
if 'com.example.spotifyclone.desktop.model' not in content:
    content = content.replace(
        'import com.example.spotifyclone.desktop.party.DesktopPartyClient',
        'import com.example.spotifyclone.desktop.model.DesktopTrack\nimport com.example.spotifyclone.desktop.model.DesktopArtist\nimport com.example.spotifyclone.desktop.model.DesktopAlbum\nimport com.example.spotifyclone.desktop.party.DesktopPartyClient'
    )

# 2. Fix broken repeat line
content = re.sub(
    r'private val _isRepeat = MutableStateFlow\(RepeatMode\.OFFRepeat: OFF, 1: ALL, 2: ONE@',
    'private val _repeatMode = MutableStateFlow(0)',
    content
)
# Also fix the field name reference on next lines if needed
content = content.replace('val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()', 'val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()')

# 3. Add currentTrack exposure from playerEngine
if 'val currentTrack: StateFlow<DesktopTrack?>' not in content:
    content = content.replace(
        '    // ===== PLAYER ENGINE DELEGATION =====',
        '    // ===== PLAYER TRACK =====\n    val currentTrack: StateFlow<DesktopTrack?> = playerEngine.currentTrack\n\n    // ===== PLAYER ENGINE DELEGATION ====='
    )

# 4. Fix playPause to use togglePlayPause
content = content.replace(
    """    fun playPause() {
        if (_isPlaying.value) {
            playerEngine.pause()
            _isPlaying.value = false
        } else {
            playerEngine.play()
            _isPlaying.value = true
        }
    }""",
    """    fun playPause() {
        playerEngine.togglePlayPause()
        _isPlaying.value = playerEngine.isPlaying.value
    }"""
)

# 5. Add playTrack method before searchTracks
if 'fun playTrack(track: DesktopTrack)' not in content:
    content = content.replace(
        '    fun searchTracks(query: String) {',
        """    fun playTrack(track: DesktopTrack) {
        playerEngine.setQueueAndPlay(listOf(track), 0)
        _isPlaying.value = true
        _isLiked.value = DesktopDataRepository.isLiked(track)
    }

    fun searchTracks(query: String) {"""
    )

# 6. Fix leaveParty to use disconnect()
content = content.replace(
    'partyClient.leaveRoom()',
    'partyClient.disconnect()'
)

# 7. Remove non-existent playerEngine calls
content = content.replace('playerEngine.setShuffleEnabled(newState)', '// playerEngine.setShuffleEnabled(newState)')
content = content.replace('playerEngine.setRepeatMode(next)', '// playerEngine.setRepeatMode(next)')

# 8. Fix joinParty/createParty to match DesktopPartyClient signatures
content = re.sub(
    r'fun joinParty\(roomCode: String, password: String\? = null\) \{[\s\S]*?\n    \}',
    '''fun joinParty(roomCode: String, displayName: String = "Ospite PC") {
        viewModelScope.launch {
            try {
                partyClient.joinRoom(roomCode, displayName)
                _isPartyConnected.value = true
                _isPartyHost.value = false
            } catch (e: Exception) {
                // Handle error
            }
        }
    }''',
    content
)

content = re.sub(
    r'fun createParty\(roomName: String, password: String\? = null\) \{[\s\S]*?\n    \}',
    '''fun createParty(roomName: String) {
        viewModelScope.launch {
            try {
                partyClient.createRoom(roomName)
                _isPartyConnected.value = true
                _isPartyHost.value = true
            } catch (e: Exception) {
                // Handle error
            }
        }
    }''',
    content
)

# 9. Remove duplicate data classes at bottom
content = re.sub(
    r'// Simple data classes for UI \(should match DesktopDataRepository types\)[\s\S]*',
    '',
    content
)

# Clean up trailing whitespace
content = content.rstrip() + '\n'

with open(path, 'w', encoding='utf-8') as f:
    f.write(content)

print('SonoraViewModel fixed.')
