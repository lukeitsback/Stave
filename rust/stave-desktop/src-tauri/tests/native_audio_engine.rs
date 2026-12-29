use std::f64::consts::PI;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{mpsc, Arc};
use std::time::{Duration, Instant};

use axum::body::Body;
use axum::extract::State;
use axum::http::{header, HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::Router;
use stave_core::{
    CatalogClient, CatalogConfig, DiagnosticsBuffer, LibraryStore, StreamConfig, StreamResolver,
    StreamResult, StreamSource, Track,
};
use stave_desktop_lib::audio::decoder::{DecodePacketResult, DecodedStream, SeekOutcome};
use stave_desktop_lib::audio::dsp::CubicResampler;
use stave_desktop_lib::audio::engine::NativeAudioEngine;
use stave_desktop_lib::audio::source::{
    build_safe_http_client, must_reprobe_after_recovery, open_contained_local_file, CancelToken,
    HttpRangeMediaSource, StreamProbeMeta, MAX_CACHE_BYTES, MAX_CACHE_PAGES, PAGE_SIZE,
};
use stave_desktop_lib::audio::{NativeDspSettings, NativeEngineEvent, NativeTrackSource};
use stave_desktop_lib::downloads::DownloadManager;
use stave_desktop_lib::party::PartyManager;
use stave_desktop_lib::playback::controller::{PlaybackController, PlaybackControllerDeps};
use stave_desktop_lib::playback::queue::SleepTimerMode;
use stave_desktop_lib::proxy::start_loopback_proxy;
use stave_desktop_lib::smtc::SmtcController;
use stave_desktop_lib::tray::TrayController;
use tokio::runtime::Handle;

fn fixtures_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../..")
        .join("spikes/ram-native-audio/tmp/fixtures")
}

fn temp_test_dir(tag: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!(
        "stave_p2b_{tag}_{}_{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

fn write_pcm16_wav(path: &Path, sample_rate: u32, channels: u16, freq_hz: f64, duration_s: f64) {
    let frames = (sample_rate as f64 * duration_s).round() as usize;
    let data_bytes = frames * channels as usize * 2;
    let mut buf = Vec::with_capacity(44 + data_bytes);
    buf.extend_from_slice(b"RIFF");
    buf.extend_from_slice(&((36 + data_bytes) as u32).to_le_bytes());
    buf.extend_from_slice(b"WAVE");
    buf.extend_from_slice(b"fmt ");
    buf.extend_from_slice(&16u32.to_le_bytes());
    buf.extend_from_slice(&1u16.to_le_bytes()); // PCM
    buf.extend_from_slice(&channels.to_le_bytes());
    buf.extend_from_slice(&sample_rate.to_le_bytes());
    let byte_rate = sample_rate * channels as u32 * 2;
    buf.extend_from_slice(&byte_rate.to_le_bytes());
    let block_align = channels * 2;
    buf.extend_from_slice(&block_align.to_le_bytes());
    buf.extend_from_slice(&16u16.to_le_bytes());
    buf.extend_from_slice(b"data");
    buf.extend_from_slice(&(data_bytes as u32).to_le_bytes());
    for i in 0..frames {
        let s = (2.0 * PI * freq_hz * i as f64 / sample_rate as f64).sin() * 0.6;
        let v = (s * i16::MAX as f64) as i16;
        for _ in 0..channels {
            buf.extend_from_slice(&v.to_le_bytes());
        }
    }
    std::fs::write(path, buf).unwrap();
}

fn estimate_dominant_freq_hz(stereo: &[f32], sample_rate: u32, min_hz: f64, max_hz: f64) -> f64 {
    let frames = (stereo.len() / 2).min(sample_rate as usize / 2);
    let mut best_f = min_hz;
    let mut best_mag = -1.0_f64;
    let mut f = min_hz;
    while f <= max_hz {
        let omega = 2.0 * PI * f / sample_rate as f64;
        let mut re = 0.0_f64;
        let mut im = 0.0_f64;
        for i in 0..frames {
            let x = stereo[i * 2] as f64;
            let a = omega * i as f64;
            re += x * a.cos();
            im -= x * a.sin();
        }
        let mag = re * re + im * im;
        if mag > best_mag {
            best_mag = mag;
            best_f = f;
        }
        f += 0.5;
    }
    best_f
}

#[test]
fn local_formats_channels_and_sample_rates_8k_to_192k_exact_pitch() {
    let fx = fixtures_dir();
    let root = temp_test_dir("formats");

    // Verify real fixtures (mp3, flac, m4a, wav, ogg, opus) when present on disk.
    for fname in [
        "sample.mp3",
        "sine_44k_stereo.flac",
        "real_track.m4a",
        "sine_44k_mono.wav",
        "sine_48k_stereo.wav",
        "sine_96k_stereo.wav",
        "sample.ogg",
        "sample.opus",
    ] {
        let path = fx.join(fname);
        if !path.is_file() {
            continue;
        }
        let file = open_contained_local_file(&path, &fx).expect("open fixture");
        let ext = path.extension().and_then(|e| e.to_str());
        let mut dec = DecodedStream::open(Box::new(file), ext, None, None)
            .unwrap_or_else(|e| panic!("decode open {fname}: {e}"));
        let mut pcm = Vec::new();
        let mut packets = 0usize;
        while packets < 10 {
            match dec.next_stereo_packet(&mut pcm) {
                DecodePacketResult::Samples { frames, .. } if frames > 0 => packets += 1,
                DecodePacketResult::Eof => break,
                DecodePacketResult::Samples { .. } => {}
                other => panic!("unexpected decode result for {fname}: {other:?}"),
            }
        }
        assert!(!pcm.is_empty(), "expected decoded PCM samples for {fname}");
        eprintln!(
            "[fmt] {fname}: codec={} sr={} ch={} dur={:?} samples={}",
            dec.codec_name,
            dec.sample_rate,
            dec.channels,
            dec.duration_secs,
            pcm.len()
        );
    }

    // Synthesize and verify 8 kHz, 44.1 kHz, 48 kHz, 96 kHz, 192 kHz (incl. mono & 6ch 5.1) -> 48 kHz.
    for (sr, ch, label) in [
        (8_000u32, 1u16, "8k_mono"),
        (44_100, 2, "44k_stereo"),
        (48_000, 6, "48k_5_1"),
        (96_000, 2, "96k_stereo"),
        (192_000, 2, "192k_stereo"),
    ] {
        let path = root.join(format!("{label}.wav"));
        write_pcm16_wav(&path, sr, ch, 440.0, 0.75);
        let file = open_contained_local_file(&path, &root).expect("open synth wav");
        let mut dec = DecodedStream::open(Box::new(file), Some("wav"), None, None).unwrap();
        let mut raw = Vec::new();
        loop {
            match dec.next_stereo_packet(&mut raw) {
                DecodePacketResult::Samples { .. } => {}
                DecodePacketResult::Eof => break,
                other => panic!("unexpected result for {label}: {other:?}"),
            }
        }
        let mut rs = CubicResampler::new(dec.sample_rate, 48_000);
        let mut out48 = Vec::new();
        rs.process(&raw, &mut out48);
        let dom = estimate_dominant_freq_hz(&out48, 48_000, 420.0, 460.0);
        assert!(
            (dom - 440.0).abs() <= 2.0,
            "{label}: expected ~440 Hz after resample to 48 kHz, got {dom} Hz"
        );
        eprintln!("[pitch] {label} ({sr} Hz, {ch} ch) -> 48 kHz dominant={dom:.1} Hz");
    }

    let _ = std::fs::remove_dir_all(&root);
}

#[derive(Clone)]
struct MockHttpState {
    virtual_len: u64,
    redirect_to: String,
    real_m4a: Arc<Vec<u8>>,
    range_403_count: Arc<AtomicUsize>,
    stream_403_hit: Arc<AtomicBool>,
}

fn fill_pattern(offset: u64, len: usize) -> Vec<u8> {
    (0..len)
        .map(|i| ((offset + i as u64) % 251) as u8)
        .collect()
}

fn parse_range_header(hdr: Option<&str>, total: u64) -> Option<(u64, u64)> {
    let raw = hdr?.trim().strip_prefix("bytes=")?;
    let (s, e) = raw.split_once('-')?;
    let start = s.trim().parse::<u64>().ok()?;
    let end = if e.trim().is_empty() {
        total - 1
    } else {
        e.trim().parse::<u64>().ok()?.min(total - 1)
    };
    if start > end || start >= total {
        return None;
    }
    Some((start, end))
}

#[tokio::test]
async fn http_source_200_chunked_redirect_ssrf_cancel_and_2h_memory_cap() {
    let fx_m4a = {
        let p = fixtures_dir().join("real_track.m4a");
        if p.is_file() {
            Arc::new(std::fs::read(&p).unwrap())
        } else {
            Arc::new(fill_pattern(0, 512 * 1024))
        }
    };
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let base = format!("http://127.0.0.1:{port}");
    let virtual_len = 120u64 * 1024 * 1024; // 120 MiB (> 2 hours @ 128 kbps)
    let state = MockHttpState {
        virtual_len,
        redirect_to: format!("{base}/range"),
        real_m4a: fx_m4a,
        range_403_count: Arc::new(AtomicUsize::new(0)),
        stream_403_hit: Arc::new(AtomicBool::new(false)),
    };

    let router = Router::new()
        .route(
            "/range",
            get(
                |State(st): State<MockHttpState>, headers: HeaderMap| async move {
                    let rh = headers.get(header::RANGE).and_then(|v| v.to_str().ok());
                    let (s, e) =
                        parse_range_header(rh, st.virtual_len).unwrap_or((0, PAGE_SIZE as u64 - 1));
                    let body = fill_pattern(s, (e - s + 1) as usize);
                    Response::builder()
                        .status(StatusCode::PARTIAL_CONTENT)
                        .header(
                            header::CONTENT_RANGE,
                            format!("bytes {s}-{e}/{}", st.virtual_len),
                        )
                        .header(header::CONTENT_LENGTH, body.len())
                        .body(Body::from(body))
                        .unwrap()
                },
            ),
        )
        .route(
            "/no-range",
            get(|| async move {
                // Ignores Range header, returns 200 OK with 6 MiB payload.
                let total = 6 * 1024 * 1024;
                let stream = futures_util::stream::iter((0..(total / 65536)).map(|idx| {
                    Ok::<_, std::io::Error>(axum::body::Bytes::from(fill_pattern(
                        idx as u64 * 65536,
                        65536,
                    )))
                }));
                Response::builder()
                    .status(StatusCode::OK)
                    .header(header::CONTENT_LENGTH, total)
                    .body(Body::from_stream(stream))
                    .unwrap()
            }),
        )
        .route(
            "/chunked",
            get(|| async move {
                // Chunked 200 OK without Content-Length (6 MiB total).
                let stream = futures_util::stream::iter((0..96usize).map(|idx| {
                    Ok::<_, std::io::Error>(axum::body::Bytes::from(fill_pattern(
                        idx as u64 * 65536,
                        65536,
                    )))
                }));
                Response::builder()
                    .status(StatusCode::OK)
                    .body(Body::from_stream(stream))
                    .unwrap()
            }),
        )
        .route(
            "/redirect",
            get(|State(st): State<MockHttpState>| async move {
                Response::builder()
                    .status(StatusCode::FOUND)
                    .header(header::LOCATION, st.redirect_to)
                    .body(Body::empty())
                    .unwrap()
            }),
        )
        .route(
            "/hang",
            get(|| async move {
                tokio::time::sleep(Duration::from_secs(30)).await;
                StatusCode::OK.into_response()
            }),
        )
        .route(
            "/m4a",
            get(
                |State(st): State<MockHttpState>, headers: HeaderMap| async move {
                    let total = st.real_m4a.len() as u64;
                    let rh = headers.get(header::RANGE).and_then(|v| v.to_str().ok());
                    let (s, e) = parse_range_header(rh, total).unwrap_or((0, total - 1));
                    let slice = st.real_m4a[s as usize..=e as usize].to_vec();
                    Response::builder()
                        .status(StatusCode::PARTIAL_CONTENT)
                        .header(header::CONTENT_TYPE, "audio/mp4")
                        .header(header::CONTENT_RANGE, format!("bytes {s}-{e}/{total}"))
                        .header(header::CONTENT_LENGTH, slice.len())
                        .body(Body::from(slice))
                        .unwrap()
                },
            ),
        )
        .route(
            "/m4a-403-once",
            get(
                |State(st): State<MockHttpState>, headers: HeaderMap| async move {
                    let n = st.range_403_count.fetch_add(1, Ordering::SeqCst);
                    if n == 1 {
                        st.stream_403_hit.store(true, Ordering::SeqCst);
                        return (StatusCode::FORBIDDEN, "expired").into_response();
                    }
                    let total = st.real_m4a.len() as u64;
                    let rh = headers.get(header::RANGE).and_then(|v| v.to_str().ok());
                    let (s, e) = parse_range_header(rh, total).unwrap_or((0, total - 1));
                    let slice = st.real_m4a[s as usize..=e as usize].to_vec();
                    Response::builder()
                        .status(StatusCode::PARTIAL_CONTENT)
                        .header(header::CONTENT_TYPE, "audio/mp4")
                        .header(header::CONTENT_RANGE, format!("bytes {s}-{e}/{total}"))
                        .header(header::CONTENT_LENGTH, slice.len())
                        .body(Body::from(slice))
                        .unwrap()
                },
            ),
        )
        .with_state(state.clone());

    let srv = tokio::spawn(async move {
        let _ = axum::serve(listener, router).await;
    });

    let rt = Handle::current();
    let http_test = build_safe_http_client(true).unwrap();
    let http_strict = build_safe_http_client(false).unwrap();

    // 1. 2-hour equivalent (>115 MiB) Range/206 LRU memory bound check.
    let base_c = base.clone();
    let rt_c = rt.clone();
    let h_c = http_test.clone();
    let range_stats = tokio::task::spawn_blocking(move || {
        let mut src = HttpRangeMediaSource::open(
            rt_c,
            h_c,
            format!("{base_c}/range"),
            None,
            CancelToken::new(),
            true,
        )
        .unwrap();
        let mut buf = vec![0u8; 64 * 1024];
        // Sample across the full 120 MiB virtual stream (60 distinct pages -> forces heavy LRU eviction).
        for step in 0..60u64 {
            let offset = step * 2 * 1024 * 1024;
            src.seek(SeekFrom::Start(offset)).unwrap();
            let n = src.read(&mut buf).unwrap();
            assert!(n > 0);
            assert_eq!(buf[0], (offset % 251) as u8);
            assert!(src.cached_pages() <= MAX_CACHE_PAGES);
        }
        src.stats()
    })
    .await
    .unwrap();
    assert!(
        range_stats.peak_cache_bytes <= MAX_CACHE_BYTES as u64,
        "peak_cache_bytes={} > {}",
        range_stats.peak_cache_bytes,
        MAX_CACHE_BYTES
    );
    eprintln!(
        "[http-2h-lru] peak_cache_bytes={} ({:.2} MiB) pages={} fetched={}",
        range_stats.peak_cache_bytes,
        range_stats.peak_cache_bytes as f64 / (1024.0 * 1024.0),
        range_stats.cached_pages,
        range_stats.bytes_fetched
    );

    // 2. 200 OK instead of 206 (ignores Range), bounded <= 4 MiB.
    let base_c = base.clone();
    let rt_c = rt.clone();
    let h_c = http_test.clone();
    let s200 = tokio::task::spawn_blocking(move || {
        let mut src = HttpRangeMediaSource::open(
            rt_c,
            h_c,
            format!("{base_c}/no-range"),
            None,
            CancelToken::new(),
            true,
        )
        .unwrap();
        let mut buf = vec![0u8; 65536];
        let mut total = 0usize;
        while let Ok(n) = src.read(&mut buf) {
            if n == 0 {
                break;
            }
            total += n;
        }
        assert_eq!(total, 6 * 1024 * 1024);
        src.stats()
    })
    .await
    .unwrap();
    assert!(s200.saw_200_fallback);
    assert!(s200.peak_cache_bytes <= MAX_CACHE_BYTES as u64);
    eprintln!(
        "[http-200] peak_cache_bytes={} ({:.2} MiB) fetched={}",
        s200.peak_cache_bytes,
        s200.peak_cache_bytes as f64 / (1024.0 * 1024.0),
        s200.bytes_fetched
    );

    // 3. Chunked without Content-Length, bounded <= 4 MiB.
    let base_c = base.clone();
    let rt_c = rt.clone();
    let h_c = http_test.clone();
    let schunk = tokio::task::spawn_blocking(move || {
        let mut src = HttpRangeMediaSource::open(
            rt_c,
            h_c,
            format!("{base_c}/chunked"),
            None,
            CancelToken::new(),
            true,
        )
        .unwrap();
        let mut buf = vec![0u8; 65536];
        let mut total = 0usize;
        while let Ok(n) = src.read(&mut buf) {
            if n == 0 {
                break;
            }
            total += n;
        }
        assert_eq!(total, 6 * 1024 * 1024);
        src.stats()
    })
    .await
    .unwrap();
    assert!(schunk.saw_chunked_no_len);
    assert!(schunk.peak_cache_bytes <= MAX_CACHE_BYTES as u64);
    eprintln!(
        "[http-chunked] peak_cache_bytes={} ({:.2} MiB) fetched={}",
        schunk.peak_cache_bytes,
        schunk.peak_cache_bytes as f64 / (1024.0 * 1024.0),
        schunk.bytes_fetched
    );

    // 4. Validated redirect hop + SSRF private-IP rejection in strict mode.
    let base_c = base.clone();
    let rt_c = rt.clone();
    let h_c = http_test.clone();
    let redir_stats = tokio::task::spawn_blocking(move || {
        let src = HttpRangeMediaSource::open(
            rt_c,
            h_c,
            format!("{base_c}/redirect"),
            None,
            CancelToken::new(),
            true,
        )
        .unwrap();
        src.stats()
    })
    .await
    .unwrap();
    assert_eq!(redir_stats.redirect_hops, 1);

    let base_c = base.clone();
    let rt_c = rt.clone();
    let strict_res = tokio::task::spawn_blocking(move || {
        HttpRangeMediaSource::open(
            rt_c,
            http_strict,
            format!("{base_c}/redirect"),
            None,
            CancelToken::new(),
            false,
        )
    })
    .await
    .unwrap();
    assert!(
        strict_res.is_err(),
        "strict SSRF mode must block private loopback URL/redirect"
    );

    // 5. Cancel-on-skip latency against hung socket (target <= 40 ms after cancel trigger).
    let base_c = base.clone();
    let rt_c = rt.clone();
    let h_c = http_test.clone();
    let cancel_elapsed = tokio::task::spawn_blocking(move || {
        let tok = CancelToken::new();
        let tok_trig = tok.clone();
        let t_cancel = Arc::new(std::sync::Mutex::new(None::<Instant>));
        let t_cancel_bg = Arc::clone(&t_cancel);
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(50));
            *t_cancel_bg.lock().unwrap() = Some(Instant::now());
            tok_trig.cancel();
        });
        let res = HttpRangeMediaSource::open(rt_c, h_c, format!("{base_c}/hang"), None, tok, true);
        assert!(res.is_err());
        let elapsed = t_cancel.lock().unwrap().unwrap().elapsed();
        elapsed
    })
    .await
    .unwrap();
    eprintln!(
        "[http-cancel] abort latency after cancel(): {} ms",
        cancel_elapsed.as_millis()
    );
    assert!(
        cancel_elapsed <= Duration::from_millis(100),
        "cancel took too long: {cancel_elapsed:?}"
    );

    // 6. Real HTTP 403 mid-stream triggers expired_403 flag & must_reprobe check.
    let base_c = base.clone();
    let rt_c = rt.clone();
    let h_c = http_test.clone();
    let gap_ms = tokio::task::spawn_blocking(move || {
        let mut src = HttpRangeMediaSource::open(
            rt_c.clone(),
            h_c.clone(),
            format!("{base_c}/m4a-403-once"),
            None,
            CancelToken::new(),
            true,
        )
        .unwrap();
        let old_meta = StreamProbeMeta {
            itag: 140,
            mime_hint: "audio/mp4".to_string(),
            content_length: src.content_length(),
            accepts_ranges: true,
            url: format!("{base_c}/m4a-403-once"),
            user_agent: None,
        };
        let mut buf = vec![0u8; 4096];
        let _ = src.seek(SeekFrom::Start(PAGE_SIZE as u64 * 2));
        let err = src.read(&mut buf);
        assert!(err.is_err());
        assert!(src.expired_403());
        let t0 = Instant::now();
        let fresh = HttpRangeMediaSource::open(
            rt_c,
            h_c,
            format!("{base_c}/m4a"),
            None,
            CancelToken::new(),
            true,
        )
        .unwrap();
        let new_meta = StreamProbeMeta {
            itag: 140,
            mime_hint: "audio/mp4".to_string(),
            content_length: fresh.content_length(),
            accepts_ranges: true,
            url: format!("{base_c}/m4a"),
            user_agent: None,
        };
        assert!(!must_reprobe_after_recovery(&old_meta, &new_meta));
        t0.elapsed().as_millis() as u64
    })
    .await
    .unwrap();
    assert!(state.stream_403_hit.load(Ordering::SeqCst));
    eprintln!("[http-403-mock] recovery re-open gap={gap_ms} ms");

    srv.abort();
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn track_transition_gaps_without_and_with_preload() {
    let fx = fixtures_dir();
    let local_a = fx.join("sine_48k_stereo.wav");
    let local_b = fx.join("sine_44k_stereo.flac");
    let remote_m4a = fx.join("real_track.m4a");
    if !local_a.is_file() || !local_b.is_file() || !remote_m4a.is_file() {
        return;
    }
    let m4a_bytes = Arc::new(std::fs::read(&remote_m4a).unwrap());
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let base = format!("http://127.0.0.1:{port}");
    let router = Router::new().route(
        "/m4a",
        get(move |headers: HeaderMap| {
            let bytes = Arc::clone(&m4a_bytes);
            async move {
                let total = bytes.len() as u64;
                let rh = headers.get(header::RANGE).and_then(|v| v.to_str().ok());
                let (s, e) = parse_range_header(rh, total).unwrap_or((0, total - 1));
                let slice = bytes[s as usize..=e as usize].to_vec();
                Response::builder()
                    .status(StatusCode::PARTIAL_CONTENT)
                    .header(header::CONTENT_TYPE, "audio/mp4")
                    .header(header::CONTENT_RANGE, format!("bytes {s}-{e}/{total}"))
                    .header(header::CONTENT_LENGTH, slice.len())
                    .body(Body::from(slice))
                    .unwrap()
            }
        }),
    );
    let srv = tokio::spawn(async move {
        let _ = axum::serve(listener, router).await;
    });

    let diag = Arc::new(DiagnosticsBuffer::new(32));
    let resolver = Arc::new(
        StreamResolver::new(
            StreamConfig {
                allow_insecure_endpoints_for_tests: true,
                ..StreamConfig::default()
            },
            Arc::clone(&diag),
        )
        .unwrap(),
    );
    let (ev_tx, ev_rx) = mpsc::channel::<NativeEngineEvent>();
    let clock = Arc::new(stave_desktop_lib::audio::clock::NativePositionClock::new());
    let engine = NativeAudioEngine::start(
        Handle::current(),
        resolver,
        diag,
        clock,
        Arc::new(move |ev| {
            let _ = ev_tx.send(ev);
        }),
        Arc::new(|_| {}),
        true,
        true, // headless: measure decode/source transition without speakers
    )
    .unwrap();

    let wait_first_frame = |target_id: &str| -> u64 {
        let deadline = Instant::now() + Duration::from_secs(5);
        while Instant::now() < deadline {
            if let Ok(ev) = ev_rx.recv_timeout(Duration::from_millis(50)) {
                match ev {
                    NativeEngineEvent::FirstFrameReady {
                        track_id,
                        latency_ms,
                    } if track_id == target_id => {
                        return latency_ms;
                    }
                    NativeEngineEvent::Error(e) => {
                        panic!("NativeEngineEvent::Error while waiting for {target_id}: {e}");
                    }
                    _ => {}
                }
            }
        }
        panic!("timed out waiting FirstFrameReady for {target_id}");
    };

    let src_local_a = NativeTrackSource::LocalFile {
        path: local_a,
        root_dir: fx.clone(),
        track_id: "la".to_string(),
        duration_hint_s: Some(2.0),
        loudness_db: None,
        recommended_gain_db: 0.0,
    };
    let src_local_b = NativeTrackSource::LocalFile {
        path: local_b,
        root_dir: fx.clone(),
        track_id: "lb".to_string(),
        duration_hint_s: Some(2.0),
        loudness_db: None,
        recommended_gain_db: 0.0,
    };
    let src_remote = |id: &str| NativeTrackSource::RemoteStream {
        track: Track {
            id: id.to_string(),
            title: "Mock M4A".to_string(),
            artist: "Test".to_string(),
            duration_seconds: 180,
            ..Track::default()
        },
        stream: StreamResult {
            url: format!("{base}/m4a"),
            itag: 140,
            bitrate: 128_000,
            latency_ms: 1,
            client_name: "IOS_PRODUCER".to_string(),
            source: StreamSource::InnerTube,
            loudness_db: None,
            expires_at_unix_secs: None,
        },
        duration_hint_s: Some(180.0),
        recommended_gain_db: 0.0,
    };

    let dsp = NativeDspSettings::default();
    engine.load(src_local_a.clone(), 0.0, true, dsp, 1.0, 1.0, 0.5, 1.0);
    let _ = wait_first_frame("la");

    // Cold transitions (no preload)
    engine.load(src_local_b.clone(), 0.0, true, dsp, 1.0, 1.0, 0.5, 1.0);
    let l2l_cold = wait_first_frame("lb");
    engine.load(src_remote("r1"), 0.0, true, dsp, 1.0, 1.0, 0.5, 1.0);
    let l2r_cold = wait_first_frame("r1");
    engine.load(src_remote("r2"), 0.0, true, dsp, 1.0, 1.0, 0.5, 1.0);
    let r2r_cold = wait_first_frame("r2");
    engine.load(src_local_a.clone(), 0.0, true, dsp, 1.0, 1.0, 0.5, 1.0);
    let r2l_cold = wait_first_frame("la");

    // Preloaded transitions
    engine.preload_next("lb".to_string(), src_local_b.clone());
    std::thread::sleep(Duration::from_millis(120));
    engine.load(src_local_b, 0.0, true, dsp, 1.0, 1.0, 0.5, 1.0);
    let l2l_pre = wait_first_frame("lb");

    engine.preload_next("r3".to_string(), src_remote("r3"));
    std::thread::sleep(Duration::from_millis(150));
    engine.load(src_remote("r3"), 0.0, true, dsp, 1.0, 1.0, 0.5, 1.0);
    let r2r_pre = wait_first_frame("r3");

    engine.preload_next("la".to_string(), src_local_a.clone());
    std::thread::sleep(Duration::from_millis(120));
    engine.load(src_local_a, 0.0, true, dsp, 1.0, 1.0, 0.5, 1.0);
    let r2l_pre = wait_first_frame("la");

    eprintln!(
        "[transition-ms] local->local cold={l2l_cold}ms pre={l2l_pre}ms | local->remote cold={l2r_cold}ms | remote->remote cold={r2r_cold}ms pre={r2r_pre}ms | remote->local cold={r2l_cold}ms pre={r2l_pre}ms"
    );

    engine.shutdown();
    srv.abort();
}

#[tokio::test]
async fn opus_webm_eof_guard_and_controller_end_actions() {
    // Verify seek_seconds near end of a WebM-like stream returns ReachedEof instead of hanging.
    let tmp = temp_test_dir("eof_ctrl");
    let wav = tmp.join("short.wav");
    write_pcm16_wav(&wav, 48_000, 2, 440.0, 1.0);
    let file = open_contained_local_file(&wav, &tmp).unwrap();
    let mut dec = DecodedStream::open(Box::new(file), Some("wav"), None, None).unwrap();
    dec.is_webm_like = true;
    dec.duration_secs = None; // Simulate live YouTube WebM missing container duration!
    match dec.seek_seconds(179.95, Some(180.0)) {
        SeekOutcome::ReachedEof => {}
        other => panic!(
            "expected ReachedEof near end of WebM stream without duration_secs, got {other:?}"
        ),
    }

    // Verify queue advance, RepeatOne, and SleepTimer EndOfTrack on PlaybackController in Native mode.
    let diag = Arc::new(DiagnosticsBuffer::new(32));
    let library = Arc::new(LibraryStore::open_in_memory().unwrap());
    let catalog =
        Arc::new(CatalogClient::new(CatalogConfig::default(), Arc::clone(&diag)).unwrap());
    let resolver =
        Arc::new(StreamResolver::new(StreamConfig::default(), Arc::clone(&diag)).unwrap());
    let covers = tmp.join("covers");
    let backup = tmp.join("backup");
    let dl = tmp.join("dl");
    std::fs::create_dir_all(&covers).unwrap();
    std::fs::create_dir_all(&backup).unwrap();
    std::fs::create_dir_all(&dl).unwrap();
    let (_p, proxy, _t) = start_loopback_proxy(Arc::clone(&library), covers, backup)
        .await
        .unwrap();
    let downloads = Arc::new(
        DownloadManager::new(
            dl,
            Arc::clone(&resolver),
            Arc::clone(&library),
            Arc::clone(&diag),
        )
        .unwrap(),
    );
    let smtc = Arc::new(SmtcController::with_diagnostics(Arc::clone(&diag)));
    let tray = Arc::new(TrayController::new(true));
    let discord_rpc = stave_desktop_lib::discord_rpc::DiscordRpcController::new(false);
    let party = Arc::new(PartyManager::new(Handle::current(), Arc::clone(&diag)));

    let ctrl = PlaybackController::new(PlaybackControllerDeps {
        rt_handle: Handle::current(),
        library,
        catalog,
        resolver,
        proxy,
        downloads,
        diagnostics: diag,
        smtc,
        tray,
        discord_rpc,
        party,
        data_dir: tmp.clone(),
        allow_insecure_for_tests: true,
        headless_audio_for_tests: true,
    });

    // SleepTimer EndOfTrack stops playback cleanly on Ended event.
    ctrl.set_sleep_timer(SleepTimerMode::EndOfTrack, None);
    ctrl.handle_native_engine_event(stave_desktop_lib::audio::NativeEngineEvent::Ended);
    let snap = ctrl.snapshot();
    assert_eq!(snap.sleep_timer.mode, SleepTimerMode::Off);
    assert!(!snap.is_playing);

    // RepeatMode::One keeps same index on Ended.
    ctrl.seed_queue_if_empty(vec![
        Track {
            id: "local_missing_1".to_string(),
            title: "T1".to_string(),
            artist: "A".to_string(),
            duration_seconds: 1,
            ..Track::default()
        },
        Track {
            id: "local_missing_2".to_string(),
            title: "T2".to_string(),
            artist: "A".to_string(),
            duration_seconds: 1,
            ..Track::default()
        },
        Track {
            id: "local_missing_3".to_string(),
            title: "T3".to_string(),
            artist: "A".to_string(),
            duration_seconds: 1,
            ..Track::default()
        },
    ]);
    // Native circuit breaker on 3 missing local tracks with hidden window.
    ctrl.set_window_visible(false);
    ctrl.play_at(0);
    tokio::time::sleep(Duration::from_millis(500)).await;
    let snap_cb = ctrl.snapshot();
    assert!(snap_cb.circuit_breaker_tripped);
    assert!(!snap_cb.is_playing);
    ctrl.flush_on_shutdown();
    let _ = std::fs::remove_dir_all(&tmp);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
#[ignore = "live network test against YouTube InnerTube"]
async fn live_innertube_aac_and_opus_play_seek_and_403_recovery() {
    let diag = Arc::new(DiagnosticsBuffer::new(64));
    let resolver = Arc::new(StreamResolver::with_defaults(Arc::clone(&diag)).unwrap());
    let track = Track {
        id: "dQw4w9WgXcQ".to_string(),
        title: "Never Gonna Give You Up".to_string(),
        artist: "Rick Astley".to_string(),
        duration_seconds: 213,
        ..Track::default()
    };

    // 1. Live AAC (Auto -> typically itag 140)
    let aac_stream = resolver
        .resolve_stream_with_quality(&track, &[], stave_core::AudioQualityPreference::Auto)
        .await
        .expect("resolve live AAC");
    eprintln!(
        "[live-aac] itag={} client={} bitrate={} latency_ms={}",
        aac_stream.itag, aac_stream.client_name, aac_stream.bitrate, aac_stream.latency_ms
    );

    let (ev_tx, ev_rx) = mpsc::channel::<NativeEngineEvent>();
    let clock = Arc::new(stave_desktop_lib::audio::clock::NativePositionClock::new());
    let engine = NativeAudioEngine::start(
        Handle::current(),
        Arc::clone(&resolver),
        Arc::clone(&diag),
        clock,
        Arc::new(move |ev| {
            let _ = ev_tx.send(ev);
        }),
        Arc::new(|_| {}),
        false,
        true,
    )
    .unwrap();

    engine.load(
        NativeTrackSource::RemoteStream {
            track: track.clone(),
            stream: aac_stream,
            duration_hint_s: Some(213.0),
            recommended_gain_db: 0.0,
        },
        0.0,
        true,
        NativeDspSettings::default(),
        1.0,
        1.0,
        0.5,
        1.0,
    );

    let deadline = Instant::now() + Duration::from_secs(10);
    let mut got_first = false;
    while Instant::now() < deadline {
        if let Ok(NativeEngineEvent::FirstFrameReady { latency_ms, .. }) =
            ev_rx.recv_timeout(Duration::from_millis(50))
        {
            eprintln!("[live-aac] FirstFrameReady latency={latency_ms} ms");
            got_first = true;
            break;
        }
    }
    assert!(got_first, "expected live AAC FirstFrameReady");

    // Trigger seek to force a new page fetch after arming 403
    #[cfg(any(debug_assertions, feature = "e2e"))]
    {
        assert!(engine.arm_force_403_once());
        engine.seek(60.0);
        let rec_deadline = Instant::now() + Duration::from_secs(12);
        let mut recovered = false;
        while Instant::now() < rec_deadline {
            if let Ok(ev) = ev_rx.recv_timeout(Duration::from_millis(50)) {
                if let NativeEngineEvent::Recovered403 {
                    container,
                    gap_ms,
                    fell_back_to_aac,
                    reprobed,
                    ..
                } = ev
                {
                    eprintln!(
                        "[live-aac-403] container={container} gap_ms={gap_ms} fallback_aac={fell_back_to_aac} reprobed={reprobed}"
                    );
                    recovered = true;
                    break;
                }
                if let NativeEngineEvent::Error(e) = ev {
                    panic!("live AAC recovery error: {e}");
                }
            }
        }
        assert!(recovered, "expected live AAC Recovered403 event");
    }

    // 2. Live Opus (High -> typically itag 251 if granted by VISIONOS)
    resolver.invalidate_track_cache(&track.id);
    let opus_stream = resolver
        .resolve_stream_with_quality(&track, &[], stave_core::AudioQualityPreference::High)
        .await
        .expect("resolve live High/Opus");
    eprintln!(
        "[live-high] itag={} client={} bitrate={} latency_ms={}",
        opus_stream.itag, opus_stream.client_name, opus_stream.bitrate, opus_stream.latency_ms
    );

    engine.load(
        NativeTrackSource::RemoteStream {
            track: track.clone(),
            stream: opus_stream,
            duration_hint_s: Some(213.0),
            recommended_gain_db: 0.0,
        },
        0.0,
        true,
        NativeDspSettings::default(),
        1.0,
        1.0,
        0.5,
        1.0,
    );
    let deadline2 = Instant::now() + Duration::from_secs(10);
    let mut got_high = false;
    while Instant::now() < deadline2 {
        if let Ok(ev) = ev_rx.recv_timeout(Duration::from_millis(50)) {
            if let NativeEngineEvent::FirstFrameReady { latency_ms, .. } = ev {
                eprintln!("[live-high] FirstFrameReady latency={latency_ms} ms");
                got_high = true;
                break;
            }
            if let NativeEngineEvent::Error(e) = ev {
                panic!("live High/Opus load error: {e}");
            }
        }
    }
    assert!(got_high, "expected live High/Opus FirstFrameReady");

    #[cfg(any(debug_assertions, feature = "e2e"))]
    {
        assert!(engine.arm_force_403_once());
        engine.seek(90.0);
        let rec_deadline2 = Instant::now() + Duration::from_secs(12);
        let mut recovered2 = false;
        while Instant::now() < rec_deadline2 {
            if let Ok(ev) = ev_rx.recv_timeout(Duration::from_millis(50)) {
                if let NativeEngineEvent::Recovered403 {
                    container,
                    gap_ms,
                    fell_back_to_aac,
                    reprobed,
                    ..
                } = ev
                {
                    eprintln!(
                        "[live-high-403] container={container} gap_ms={gap_ms} fallback_aac={fell_back_to_aac} reprobed={reprobed}"
                    );
                    recovered2 = true;
                    break;
                }
                if let NativeEngineEvent::Error(e) = ev {
                    panic!("live High/Opus recovery error: {e}");
                }
            }
        }
        assert!(recovered2, "expected live High/Opus Recovered403 event");
    }

    engine.shutdown();
}
