use std::sync::Arc;
use std::time::Duration;

use stave_core::{
    compute_loudness_gain_db, redact_sensitive_data, DiagnosticsBuffer, StaveError, StreamConfig,
    StreamResolver, StreamSource, Track,
};
use tokio::runtime::Runtime;

uniffi::setup_scaffolding!();

const VERSION_TAG: &str = "stave-core-android-slim-0.1.0";
const DIAGNOSTICS_CAPACITY: usize = 250;
const RUNTIME_SHUTDOWN_TIMEOUT: Duration = Duration::from_millis(250);

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiStaveError {
    #[error("network error: {msg}")]
    Network { msg: String },
    #[error("bot challenge: {msg}")]
    BotChallenge { msg: String },
    #[error("auth expired: {msg}")]
    AuthExpired { msg: String },
    #[error("not found: {msg}")]
    NotFound { msg: String },
    #[error("invalid input: {msg}")]
    InvalidInput { msg: String },
    #[error("internal error: {msg}")]
    Internal { msg: String },
}

impl From<StaveError> for FfiStaveError {
    fn from(err: StaveError) -> Self {
        match err {
            StaveError::Network(msg) => Self::Network {
                msg: redact_sensitive_data(&msg),
            },
            StaveError::BotChallenge(msg) => Self::BotChallenge {
                msg: redact_sensitive_data(&msg),
            },
            StaveError::AuthExpired(msg) => Self::AuthExpired {
                msg: redact_sensitive_data(&msg),
            },
            StaveError::NotFound(msg) => Self::NotFound {
                msg: redact_sensitive_data(&msg),
            },
            StaveError::InvalidInput(msg) => Self::InvalidInput {
                msg: redact_sensitive_data(&msg),
            },
            StaveError::Io(msg) | StaveError::Database(msg) => Self::Internal {
                msg: redact_sensitive_data(&msg),
            },
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTrackInput {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration_seconds: i32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiStreamResult {
    pub url: String,
    pub itag: i32,
    pub bitrate: u64,
    pub latency_ms: u64,
    pub client_name: String,
    pub source: String,
    pub loudness_db: Option<f32>,
    pub recommended_gain_db: f32,
    pub expires_at_unix_secs: Option<u64>,
}

#[derive(uniffi::Object)]
pub struct StaveCoreBridge {
    rt: Option<Runtime>,
    resolver: StreamResolver,
    diagnostics: Arc<DiagnosticsBuffer>,
}

impl Drop for StaveCoreBridge {
    fn drop(&mut self) {
        if let Some(rt) = self.rt.take() {
            if tokio::runtime::Handle::try_current().is_ok() {
                let _ = std::thread::Builder::new()
                    .name("stave-ffi-rt-drop".to_string())
                    .spawn(move || {
                        rt.shutdown_timeout(RUNTIME_SHUTDOWN_TIMEOUT);
                    });
            } else {
                rt.shutdown_timeout(RUNTIME_SHUTDOWN_TIMEOUT);
            }
        }
    }
}

impl StaveCoreBridge {
    fn block_on<F>(&self, fut: F) -> Result<F::Output, FfiStaveError>
    where
        F: std::future::Future + Send,
        F::Output: Send,
    {
        let rt = self.rt.as_ref().ok_or_else(|| FfiStaveError::Internal {
            msg: "tokio runtime is shutting down".to_string(),
        })?;
        if tokio::runtime::Handle::try_current().is_ok() {
            std::thread::scope(|s| {
                s.spawn(|| rt.block_on(fut))
                    .join()
                    .map_err(|_| FfiStaveError::Internal {
                        msg: "tokio runtime task panicked".to_string(),
                    })
            })
        } else {
            Ok(rt.block_on(fut))
        }
    }
}

#[uniffi::export]
impl StaveCoreBridge {
    #[uniffi::constructor]
    pub fn new(remote_config_url: Option<String>) -> Result<Arc<Self>, FfiStaveError> {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|e| FfiStaveError::Internal {
                msg: redact_sensitive_data(&format!("failed to build tokio runtime: {e}")),
            })?;

        let diagnostics = Arc::new(DiagnosticsBuffer::new(DIAGNOSTICS_CAPACITY));
        let normalized_remote_config = remote_config_url.and_then(|s| {
            let trimmed = s.trim();
            if trimmed.is_empty() {
                None
            } else {
                Some(trimmed.to_string())
            }
        });
        let config = StreamConfig {
            remote_config_url: normalized_remote_config,
            ..Default::default()
        };
        let resolver = StreamResolver::new(config, Arc::clone(&diagnostics))?;

        Ok(Arc::new(Self {
            rt: Some(rt),
            resolver,
            diagnostics,
        }))
    }

    pub fn resolve_stream(
        &self,
        track: FfiTrackInput,
        exclude_clients: Vec<String>,
    ) -> Result<FfiStreamResult, FfiStaveError> {
        let core_track = Track {
            id: track.id,
            title: track.title,
            artist: track.artist,
            album: track.album,
            duration_seconds: track.duration_seconds,
            ..Default::default()
        };

        let res = self.block_on(self.resolver.resolve_stream(&core_track, &exclude_clients))??;

        let source = match res.source {
            StreamSource::InnerTube => "innerTube",
            StreamSource::Piped => "piped",
            StreamSource::Audius => "audius",
        }
        .to_string();
        let recommended_gain_db = compute_loudness_gain_db(res.loudness_db);

        Ok(FfiStreamResult {
            url: res.url,
            itag: res.itag,
            bitrate: res.bitrate,
            latency_ms: res.latency_ms,
            client_name: res.client_name,
            source,
            loudness_db: res.loudness_db,
            recommended_gain_db,
            expires_at_unix_secs: res.expires_at_unix_secs,
        })
    }

    pub fn report_stream_failure(
        &self,
        track_id: Option<String>,
        failed_url: Option<String>,
    ) -> Option<String> {
        self.resolver
            .report_stream_failure(track_id.as_deref(), failed_url.as_deref())
    }

    pub fn last_resolved_client_for_track(&self, track_id: String) -> Option<String> {
        self.resolver.last_resolved_client_for_track(&track_id)
    }

    pub fn is_recently_bot_challenged(&self) -> bool {
        self.resolver.is_recently_bot_challenged()
    }

    pub fn clear_cache(&self) {
        self.resolver.clear_cache();
    }

    pub fn client_user_agent_for(&self, client_name: String) -> Option<String> {
        self.resolver.client_user_agent_for(&client_name)
    }

    pub fn export_redacted_diagnostics(&self) -> String {
        redact_sensitive_data(&self.diagnostics.export_text())
    }

    pub fn version_tag(&self) -> String {
        VERSION_TAG.to_string()
    }
}

#[cfg(test)]
impl StaveCoreBridge {
    fn new_with_config(config: StreamConfig) -> Result<Arc<Self>, FfiStaveError> {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|e| FfiStaveError::Internal {
                msg: redact_sensitive_data(&format!("failed to build tokio runtime: {e}")),
            })?;
        let diagnostics = Arc::new(DiagnosticsBuffer::new(DIAGNOSTICS_CAPACITY));
        let resolver = StreamResolver::new(config, Arc::clone(&diagnostics))?;
        Ok(Arc::new(Self {
            rt: Some(rt),
            resolver,
            diagnostics,
        }))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Read, Write};
    use std::net::TcpListener;
    use std::sync::mpsc;
    use std::time::{Duration, Instant};

    #[test]
    fn test_bridge_init_version_and_user_agent() {
        let bridge = StaveCoreBridge::new(None).expect("bridge init");
        assert_eq!(bridge.version_tag(), "stave-core-android-slim-0.1.0");
        assert!(bridge
            .client_user_agent_for("IOS_PRODUCER".to_string())
            .is_some());
        assert!(!bridge.is_recently_bot_challenged());
    }

    #[test]
    fn test_bridge_report_failure_and_clear_cache() {
        let bridge = StaveCoreBridge::new(None).expect("bridge init");
        let failed = bridge.report_stream_failure(
            None,
            Some("https://rr1.example/videoplayback?c=IOS_PRODUCER".to_string()),
        );
        assert_eq!(failed.as_deref(), Some("IOS_PRODUCER"));
        assert!(bridge
            .last_resolved_client_for_track("missing_track".to_string())
            .is_none());
        bridge.clear_cache();
    }

    #[test]
    fn test_error_redacts_secrets() {
        let err = FfiStaveError::from(StaveError::Network(
            "failed cookie=SID=super_secret_sid; SAPISID=abc_secret_sap token=tok_999".to_string(),
        ));
        match err {
            FfiStaveError::Network { msg } => {
                for forbidden in ["super_secret_sid", "abc_secret_sap", "tok_999"] {
                    assert!(
                        !msg.contains(forbidden),
                        "expected `{forbidden}` to be redacted in `{msg}`"
                    );
                }
            }
            other => panic!("expected Network variant, got {other:?}"),
        }
    }

    #[test]
    fn test_export_redacted_diagnostics_does_not_leak() {
        let bridge = StaveCoreBridge::new(None).expect("bridge init");
        bridge.diagnostics.log(
            "test_diag",
            "cookie=SID=diag_secret_sid; SAPISID=diag_secret_sap Bearer diag_bearer user@example.com",
        );
        let _ = bridge.report_stream_failure(
            None,
            Some("https://rr1.example/videoplayback?c=IOS_PRODUCER&sig=diag_sig_123".to_string()),
        );
        let exported = bridge.export_redacted_diagnostics();
        for forbidden in [
            "diag_secret_sid",
            "diag_secret_sap",
            "diag_bearer",
            "user@example.com",
            "diag_sig_123",
        ] {
            assert!(
                !exported.contains(forbidden),
                "expected `{forbidden}` to be redacted in `{exported}`"
            );
        }
        assert!(exported.contains("IOS_PRODUCER"));
    }

    #[test]
    fn test_bridge_last_resolved_client_tracks_fallback_and_matches_report_failure() {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind mock");
        let port = listener.local_addr().expect("local addr").port();
        let handle = std::thread::spawn(move || {
            for stream in listener.incoming().flatten() {
                let mut stream = stream;
                let mut buf = [0u8; 4096];
                let n = stream.read(&mut buf).unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]);
                let target = req
                    .lines()
                    .next()
                    .and_then(|l| l.split_whitespace().nth(1))
                    .unwrap_or("/");
                let body = if target.starts_with("/youtubei/v1/player") {
                    r#"{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"#
                } else if target.starts_with("/piped/search") {
                    r#"{"items":[{"url":"/watch?v=4NRXx6U8ABQ","title":"FFI Fallback","uploaderName":"Artist"}]}"#
                } else if target.starts_with("/piped/streams/") {
                    r#"{"audioStreams":[{"url":"https://piped-cdn.example/fb.m4a","bitrate":160000}]}"#
                } else {
                    "{}"
                };
                let status = if target.starts_with("/audius") {
                    "503 Service Unavailable"
                } else {
                    "200 OK"
                };
                let resp = format!(
                    "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                );
                let _ = stream.write_all(resp.as_bytes());
                let _ = stream.flush();
            }
        });

        let base = format!("http://127.0.0.1:{port}");
        let cfg = StreamConfig {
            player_url: format!("{base}/youtubei/v1/player"),
            search_url: format!("{base}/youtubei/v1/search"),
            visitor_data_url: format!("{base}/sw.js_data"),
            piped_instances: vec![format!("{base}/piped/")],
            audius_discovery_url: format!("{base}/audius_discovery"),
            audius_fallback_host: format!("{base}/audius"),
            enable_public_fallbacks: true,
            allow_insecure_endpoints_for_tests: true,
            ..Default::default()
        };
        let bridge = StaveCoreBridge::new_with_config(cfg).expect("bridge");
        let res = bridge
            .resolve_stream(
                FfiTrackInput {
                    id: "4NRXx6U8ABQ".to_string(),
                    title: "FFI Fallback".to_string(),
                    artist: "Artist".to_string(),
                    album: String::new(),
                    duration_seconds: 180,
                },
                vec![],
            )
            .expect("resolve fallback");
        assert_eq!(res.source, "piped");
        assert_eq!(
            bridge.last_resolved_client_for_track("4NRXx6U8ABQ".to_string()),
            Some("PIPED".to_string())
        );
        assert_eq!(
            bridge.report_stream_failure(Some("4NRXx6U8ABQ".to_string()), None),
            Some("PIPED".to_string())
        );
        bridge.clear_cache();
        assert_eq!(
            bridge.last_resolved_client_for_track("4NRXx6U8ABQ".to_string()),
            None
        );
        drop(handle);
    }

    #[test]
    fn test_bridge_resolve_and_drop_inside_tokio_runtime_does_not_panic() {
        let outer_rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .expect("outer rt");
        outer_rt.block_on(async {
            let bridge = StaveCoreBridge::new(None).expect("bridge");
            let err = bridge.resolve_stream(
                FfiTrackInput {
                    id: String::new(),
                    title: String::new(),
                    artist: String::new(),
                    album: String::new(),
                    duration_seconds: 0,
                },
                vec![],
            );
            assert!(matches!(err, Err(FfiStaveError::InvalidInput { .. })));
            drop(bridge);
        });
    }

    #[test]
    fn test_bridge_drop_uses_bounded_shutdown_timeout() {
        let bridge = StaveCoreBridge::new(None).expect("bridge");
        let (started_tx, started_rx) = mpsc::channel();
        bridge
            .rt
            .as_ref()
            .expect("rt present")
            .spawn_blocking(move || {
                let _ = started_tx.send(());
                std::thread::sleep(Duration::from_secs(3));
            });
        started_rx.recv().expect("blocking task started");

        let start = Instant::now();
        drop(bridge);
        let elapsed = start.elapsed();
        assert!(
            elapsed < Duration::from_secs(1),
            "expected bounded shutdown < 1s, took {elapsed:?}"
        );
    }
}
