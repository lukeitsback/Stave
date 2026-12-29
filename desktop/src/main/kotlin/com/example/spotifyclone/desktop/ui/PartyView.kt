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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.spotifyclone.desktop.ui.theme.*
import com.example.spotifyclone.desktop.ui.viewmodel.SonoraViewModel

@Composable
fun PartyView(viewModel: SonoraViewModel) {
    val isConnected by viewModel.isPartyConnected.collectAsState()
    val roomPin by viewModel.partyRoomPin.collectAsState()
    val participants by viewModel.partyParticipants.collectAsState()
    val currentTrack by viewModel.currentTrack.collectAsState()

    var inputPin by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackgroundDark)
            .padding(horizontal = 32.dp, vertical = 24.dp)
    ) {
        // Header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(SpotifyGreen.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Groups, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(26.dp))
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column {
                Text(
                    text = "Sonora Party",
                    style = MaterialTheme.typography.displayLarge.copy(fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                )
                Text(
                    text = "Ascolta musica in sincronia millisecondo con amici e familiari",
                    color = Color(0xFFA0A0A0),
                    fontSize = 13.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(28.dp))

        if (!isConnected) {
            // Join or Create Room Layout
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // Card 1: Create Room
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(
                            Brush.linearGradient(listOf(Color(0xFF0F381E), Color(0xFF161818)))
                        )
                        .border(1.dp, SpotifyGreen.copy(alpha = 0.3f), RoundedCornerShape(20.dp))
                        .padding(28.dp)
                ) {
                    Column {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SpotifyGreen),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.AddBusiness, contentDescription = null, tint = Color.Black, modifier = Modifier.size(26.dp))
                        }
                        Spacer(modifier = Modifier.height(18.dp))
                        Text("Crea una Stanza Party", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Diventa l'Host della sessione. Riceverai un codice PIN da condividere per sincronizzare la riproduzione su smartphone e PC.",
                            color = Color(0xFFA0A0A0),
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Button(
                            onClick = { viewModel.createPartyRoom() },
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen)
                        ) {
                            Text("Genera Nuova Stanza", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Card 2: Join Room
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(SurfaceContainerDark)
                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
                        .padding(28.dp)
                ) {
                    Column {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(SonicProPurpleContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Pin, contentDescription = null, tint = SonicProPurple, modifier = Modifier.size(26.dp))
                        }
                        Spacer(modifier = Modifier.height(18.dp))
                        Text("Partecipa a una Stanza", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Inserisci il codice PIN a 6 cifre comunicato dall'Host per sincronizzare subito il tuo Sonora con la stanza.",
                            color = Color(0xFFA0A0A0),
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                        Spacer(modifier = Modifier.height(16.dp))

                        OutlinedTextField(
                            value = inputPin,
                            onValueChange = { if (it.length <= 6) inputPin = it },
                            placeholder = { Text("es. 839201", color = Color.Gray) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = SurfaceContainerHighDark,
                                unfocusedContainerColor = SurfaceContainerHighDark,
                                focusedBorderColor = SpotifyGreen,
                                unfocusedBorderColor = Color.White.copy(alpha = 0.1f),
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        Button(
                            onClick = { viewModel.joinPartyRoom(inputPin.trim()) },
                            enabled = inputPin.length >= 4,
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = SonicProPurple)
                        ) {
                            Text("Entra nella Stanza", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        } else {
            // Active Session View
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF0F381E), Color(0xFF161818), Color(0xFF2D124D))
                        )
                    )
                    .border(1.dp, SpotifyGreen.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
                    .padding(28.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Surface(color = SpotifyGreen, shape = RoundedCornerShape(6.dp)) {
                            Text("SESSIONE ATTIVA SINCRO NTP", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("Codice PIN Stanza", color = Color(0xFFA0A0A0), fontSize = 13.sp)
                        Text(
                            text = roomPin,
                            color = Color.White,
                            fontSize = 42.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 4.sp
                        )
                    }

                    Button(
                        onClick = { viewModel.leavePartyRoom() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.height(44.dp)
                    ) {
                        Icon(Icons.Default.ExitToApp, contentDescription = null, tint = Color.White)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Abbandona Stanza", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Participants and Sync Track
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // Participants
                Column(modifier = Modifier.weight(1f)) {
                    Text("Partecipanti Connessi (${participants.size})", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(12.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(participants) { user ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(SurfaceContainerDark)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier.size(32.dp).clip(CircleShape).background(SpotifyGreen.copy(alpha = 0.2f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Person, contentDescription = null, tint = SpotifyGreen, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(user, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                // Currently playing in party
                Column(modifier = Modifier.weight(1f)) {
                    Text("In Riproduzione Sincrona", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(SurfaceContainerDark)
                            .padding(18.dp)
                    ) {
                        if (currentTrack != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF2A2A35)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (currentTrack!!.coverUrl.isNotEmpty()) {
                                        AsyncImage(url = currentTrack!!.coverUrl, modifier = Modifier.fillMaxSize())
                                    } else {
                                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = SpotifyGreen)
                                    }
                                }
                                Spacer(modifier = Modifier.width(16.dp))
                                Column {
                                    Text(currentTrack!!.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    Text(currentTrack!!.artist, color = Color(0xFFA0A0A0), fontSize = 13.sp, maxLines = 1)
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text("Buffer audio condiviso 100% sincronizzato", color = SpotifyGreen, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        } else {
                            Text("Nessun brano in riproduzione. Avvia una traccia dalla Home o dalla Ricerca.", color = Color(0xFFA0A0A0), fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}