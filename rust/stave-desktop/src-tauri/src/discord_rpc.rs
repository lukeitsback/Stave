use std::io::{Read, Write};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};

use serde_json::{json, Value};

use crate::i18n::NativeLocaleState;

const OPCODE_HANDSHAKE: u32 = 0;
const OPCODE_FRAME: u32 = 1;
const DEFAULT_DISCORD_CLIENT_ID: &str = "1350000000000000000";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DiscordActivity {
    pub title: String,
    pub artist: String,
    pub album: String,
    pub playing: bool,
    pub duration_seconds: u64,
    pub position_seconds: u64,
}

pub fn encode_ipc_frame(opcode: u32, payload: &Value) -> Result<Vec<u8>, String> {
    let body = serde_json::to_vec(payload).map_err(|e| format!("serialize discord frame: {e}"))?;
    let len = u32::try_from(body.len()).map_err(|_| "discord frame too large".to_string())?;
    let mut buf = Vec::with_capacity(8 + body.len());
    buf.extend_from_slice(&opcode.to_le_bytes());
    buf.extend_from_slice(&len.to_le_bytes());
    buf.extend_from_slice(&body);
    Ok(buf)
}

pub fn decode_ipc_frame(bytes: &[u8]) -> Option<(u32, Value)> {
    if bytes.len() < 8 {
        return None;
    }
    let opcode = u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
    let len = u32::from_le_bytes([bytes[4], bytes[5], bytes[6], bytes[7]]) as usize;
    if bytes.len() < 8 + len {
        return None;
    }
    let val = serde_json::from_slice::<Value>(&bytes[8..8 + len]).ok()?;
    Some((opcode, val))
}

pub fn build_set_activity_payload(
    pid: u32,
    nonce: &str,
    activity: Option<&DiscordActivity>,
    now_epoch_secs: u64,
    playing_fallback: &str,
) -> Value {
    let activity_val = match activity {
        None => Value::Null,
        Some(act) => {
            let details = if act.title.trim().is_empty() {
                "Stave Desktop"
            } else {
                act.title.trim()
            };
            let state = if act.artist.trim().is_empty() {
                playing_fallback
            } else {
                act.artist.trim()
            };
            let mut obj = json!({
                "type": 2,
                "details": details.chars().take(128).collect::<String>(),
                "state": state.chars().take(128).collect::<String>(),
            });
            if act.playing && act.duration_seconds > 0 {
                let start = now_epoch_secs.saturating_sub(act.position_seconds);
                let end = start.saturating_add(act.duration_seconds);
                obj["timestamps"] = json!({
                    "start": start,
                    "end": end,
                });
            }
            if !act.album.trim().is_empty() {
                obj["assets"] = json!({
                    "large_text": act.album.trim().chars().take(128).collect::<String>(),
                });
            }
            obj
        }
    };

    json!({
        "cmd": "SET_ACTIVITY",
        "args": {
            "pid": pid,
            "activity": activity_val,
        },
        "nonce": nonce,
    })
}

pub struct DiscordRpcController {
    locale: Arc<NativeLocaleState>,
    enabled: AtomicBool,
    client_id: String,
    lock: Mutex<()>,
    last_sent: Mutex<Option<DiscordActivity>>,
}

impl DiscordRpcController {
    pub fn new(enabled: bool) -> Arc<Self> {
        Self::new_with_locale(enabled, Arc::new(NativeLocaleState::new("en")))
    }

    pub fn new_with_locale(enabled: bool, locale: Arc<NativeLocaleState>) -> Arc<Self> {
        let client_id = std::env::var("STAVE_DISCORD_CLIENT_ID")
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty() && s.chars().all(|c| c.is_ascii_digit()))
            .unwrap_or_else(|| DEFAULT_DISCORD_CLIENT_ID.to_string());
        Arc::new(Self {
            locale,
            enabled: AtomicBool::new(enabled),
            client_id,
            lock: Mutex::new(()),
            last_sent: Mutex::new(None),
        })
    }

    pub fn is_enabled(&self) -> bool {
        self.enabled.load(Ordering::Relaxed)
    }

    pub fn set_enabled(self: &Arc<Self>, enabled: bool) {
        self.enabled.store(enabled, Ordering::Relaxed);
        if !enabled {
            let last = self.last_sent.lock().ok().and_then(|mut g| g.take());
            if last.is_some() {
                let ctrl = Arc::clone(self);
                std::thread::spawn(move || {
                    ctrl.send_activity_blocking(None);
                });
            }
        }
    }

    pub fn update(self: &Arc<Self>, activity: Option<DiscordActivity>) {
        if !self.is_enabled() {
            return;
        }
        let filtered = activity.filter(|a| a.playing && !a.title.trim().is_empty());
        if let Ok(mut guard) = self.last_sent.lock() {
            if *guard == filtered {
                return;
            }
            *guard = filtered.clone();
        }
        let ctrl = Arc::clone(self);
        std::thread::spawn(move || {
            ctrl.send_activity_blocking(filtered.as_ref());
        });
    }

    fn send_activity_blocking(&self, activity: Option<&DiscordActivity>) {
        let Ok(_guard) = self.lock.lock() else {
            return;
        };
        let now_secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let nonce = format!("stave-{now_secs}");
        let handshake = json!({
            "v": 1,
            "client_id": self.client_id,
        });
        let playing_fallback = self.locale.get().discord_playing_fallback;
        let payload = build_set_activity_payload(
            std::process::id(),
            &nonce,
            activity,
            now_secs,
            &playing_fallback,
        );
        let (Ok(hs_bytes), Ok(act_bytes)) = (
            encode_ipc_frame(OPCODE_HANDSHAKE, &handshake),
            encode_ipc_frame(OPCODE_FRAME, &payload),
        ) else {
            return;
        };
        let _ = write_discord_ipc_once(&hs_bytes, &act_bytes);
    }
}

#[cfg(windows)]
fn write_discord_ipc_once(handshake: &[u8], activity: &[u8]) -> Result<(), std::io::Error> {
    use std::fs::OpenOptions;
    for idx in 0..10 {
        let path = format!(r"\\.\pipe\discord-ipc-{idx}");
        if let Ok(mut pipe) = OpenOptions::new().read(true).write(true).open(&path) {
            pipe.write_all(handshake)?;
            pipe.flush()?;
            let mut hdr = [0u8; 8];
            let _ = pipe.read_exact(&mut hdr);
            let len = u32::from_le_bytes([hdr[4], hdr[5], hdr[6], hdr[7]]) as usize;
            if len > 0 && len <= 65_536 {
                let mut discard = vec![0u8; len];
                let _ = pipe.read_exact(&mut discard);
            }
            pipe.write_all(activity)?;
            pipe.flush()?;
            return Ok(());
        }
    }
    Ok(())
}

#[cfg(unix)]
fn write_discord_ipc_once(handshake: &[u8], activity: &[u8]) -> Result<(), std::io::Error> {
    use std::os::unix::net::UnixStream;
    let base_dirs = [
        std::env::var("XDG_RUNTIME_DIR").ok(),
        std::env::var("TMPDIR").ok(),
        Some("/tmp".to_string()),
    ];
    for dir in base_dirs.into_iter().flatten() {
        for idx in 0..10 {
            let path = format!("{}/discord-ipc-{idx}", dir.trim_end_matches('/'));
            if let Ok(mut sock) = UnixStream::connect(&path) {
                sock.write_all(handshake)?;
                sock.flush()?;
                let mut hdr = [0u8; 8];
                let _ = sock.read_exact(&mut hdr);
                let len = u32::from_le_bytes([hdr[4], hdr[5], hdr[6], hdr[7]]) as usize;
                if len > 0 && len <= 65_536 {
                    let mut discard = vec![0u8; len];
                    let _ = sock.read_exact(&mut discard);
                }
                sock.write_all(activity)?;
                sock.flush()?;
                return Ok(());
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ipc_frame_encode_decode_roundtrip() {
        let payload = json!({ "v": 1, "client_id": "123" });
        let bytes = encode_ipc_frame(OPCODE_HANDSHAKE, &payload).unwrap();
        let (op, decoded) = decode_ipc_frame(&bytes).expect("decode ok");
        assert_eq!(op, OPCODE_HANDSHAKE);
        assert_eq!(decoded, payload);
        assert!(decode_ipc_frame(&bytes[..4]).is_none());
    }

    #[test]
    fn build_set_activity_handles_playing_and_clear() {
        let act = DiscordActivity {
            title: "Track One".to_string(),
            artist: "Artist A".to_string(),
            album: "Album X".to_string(),
            playing: true,
            duration_seconds: 200,
            position_seconds: 50,
        };
        let playing_json = build_set_activity_payload(42, "n1", Some(&act), 1_000, "Playing");
        assert_eq!(playing_json["cmd"], "SET_ACTIVITY");
        assert_eq!(playing_json["args"]["activity"]["details"], "Track One");
        assert_eq!(playing_json["args"]["activity"]["timestamps"]["start"], 950);
        assert_eq!(playing_json["args"]["activity"]["timestamps"]["end"], 1_150);

        let no_artist = DiscordActivity {
            artist: "   ".to_string(),
            ..act.clone()
        };
        let fallback_json =
            build_set_activity_payload(42, "n1b", Some(&no_artist), 1_000, "Playing");
        assert_eq!(fallback_json["args"]["activity"]["state"], "Playing");

        let cleared_json = build_set_activity_payload(42, "n2", None, 1_000, "Playing");
        assert!(cleared_json["args"]["activity"].is_null());
    }
}
