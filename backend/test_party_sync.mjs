const apiKey = process.env.SONORA_API_KEY;
if (!apiKey) throw new Error("SONORA_API_KEY mancante");
const baseUrl = (process.env.SONORA_BASE_URL || "http://192.168.1.100:8000").replace(/\/$/, "");
const websocketBaseUrl = baseUrl.replace(/^http:/, "ws:").replace(/^https:/, "wss:");

const created = await fetch(`${baseUrl}/api/party/rooms`, {
  method: "POST",
  headers: { "X-API-Key": apiKey, "Content-Type": "application/json" },
  body: "{}",
}).then(async (response) => {
  if (!response.ok) throw new Error(`Creazione stanza: HTTP ${response.status}`);
  return response.json();
});

function connect(name, participantId, hostToken = "") {
  const envelope = Buffer.from(JSON.stringify({
    apiKey,
    participantId,
    displayName: name,
    hostToken,
  })).toString("base64url");
  const protocol = `sonora-auth.${envelope}`;
  return new Promise((resolve, reject) => {
    const socket = new WebSocket(`${websocketBaseUrl}/api/party/ws/${created.roomCode}`, [protocol]);
    const timeout = setTimeout(() => reject(new Error(`Connessione ${name} scaduta`)), 8000);
    socket.addEventListener("open", () => {
      clearTimeout(timeout);
      resolve(socket);
    });
    socket.addEventListener("error", () => reject(new Error(`Connessione ${name} fallita`)));
  });
}

const host = await connect("Host test", "host-test", created.hostToken);
const guest = await connect("Ospite test", "guest-test");

const hostSawGuestPlayback = new Promise((resolve, reject) => {
  const timeout = setTimeout(() => reject(new Error("L'host non ha ricevuto il brano dell'ospite")), 8000);
  host.addEventListener("message", (event) => {
    const state = JSON.parse(event.data);
    const current = state.queue?.find((item) => item.queueItemId === state.currentQueueItemId);
    if (state.isPlaying && current?.track?.id === "party-sync-test") {
      clearTimeout(timeout);
      resolve(state);
    }
  });
});

guest.send(JSON.stringify({
  action: "add_track",
  track: {
    id: "party-sync-test",
    title: "Test sincronizzazione",
    artist: "Sonora",
    album: "Party",
    coverUrl: "",
    durationSeconds: 180,
  },
}));

const finalState = await hostSawGuestPlayback;

// Replace the guest connection with a new socket using the same stable participant ID.
// Closing the stale socket afterwards must not remove the replacement from the room.
const reconnectedGuest = await connect("Ospite riconnesso", "guest-test");
await new Promise((resolve) => setTimeout(resolve, 250));
guest.close();
await new Promise((resolve) => setTimeout(resolve, 500));

const hostSawReconnectedGuest = new Promise((resolve, reject) => {
  const timeout = setTimeout(() => reject(new Error("La nuova connessione dell'ospite è stata rimossa da quella precedente")), 8000);
  host.addEventListener("message", (event) => {
    const state = JSON.parse(event.data);
    const guestIsPresent = state.participants?.some((participant) => participant.id === "guest-test");
    const reconnectedTrack = state.queue?.find((item) => item.track?.id === "party-reconnect-test");
    if (guestIsPresent && reconnectedTrack) {
      clearTimeout(timeout);
      resolve(state);
    }
  });
});

reconnectedGuest.send(JSON.stringify({
  action: "add_track",
  track: {
    id: "party-reconnect-test",
    title: "Test riconnessione",
    artist: "Sonora",
    album: "Party",
    coverUrl: "",
    durationSeconds: 120,
  },
}));

const reconnectedState = await hostSawReconnectedGuest;
console.log(`SYNC_OK room=${finalState.roomCode} participants=${finalState.participants.length} playing=${finalState.isPlaying} title=${finalState.queue[0].track.title}`);
console.log(`RECONNECT_OK participants=${reconnectedState.participants.length} queue=${reconnectedState.queue.length}`);
host.close();
reconnectedGuest.close();
