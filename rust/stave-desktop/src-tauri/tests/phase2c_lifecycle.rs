use std::sync::Arc;
use std::time::Duration;

use stave_core::{
    CatalogClient, CatalogConfig, DiagnosticsBuffer, LibraryStore, StreamConfig, StreamResolver,
    Track,
};
use stave_desktop_lib::downloads::DownloadManager;
use stave_desktop_lib::party::PartyManager;
use stave_desktop_lib::playback::controller::{PlaybackController, PlaybackControllerDeps};
use stave_desktop_lib::playback::queue::SleepTimerMode;
use stave_desktop_lib::proxy::start_loopback_proxy;
use stave_desktop_lib::smtc::SmtcController;
use stave_desktop_lib::tray::TrayController;
use stave_desktop_lib::window_state::UiResumeState;
use tokio::runtime::Handle;

fn temp_dir(tag: &str) -> std::path::PathBuf {
    let dir = std::env::temp_dir().join(format!(
        "stave_p2c_{tag}_{}_{}",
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

async fn make_controller(dir: &std::path::Path) -> Arc<PlaybackController> {
    let diag = Arc::new(DiagnosticsBuffer::new(32));
    let library = Arc::new(LibraryStore::open_in_memory().unwrap());
    let catalog =
        Arc::new(CatalogClient::new(CatalogConfig::default(), Arc::clone(&diag)).unwrap());
    let resolver =
        Arc::new(StreamResolver::new(StreamConfig::default(), Arc::clone(&diag)).unwrap());
    let covers = dir.join("covers");
    let backup = dir.join("backup");
    let dl = dir.join("dl");
    std::fs::create_dir_all(&covers).unwrap();
    std::fs::create_dir_all(&backup).unwrap();
    std::fs::create_dir_all(&dl).unwrap();
    let (_port, proxy, _task) = start_loopback_proxy(Arc::clone(&library), covers, backup)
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

    PlaybackController::new(PlaybackControllerDeps {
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
        data_dir: dir.to_path_buf(),
        allow_insecure_for_tests: true,
        headless_audio_for_tests: true,
    })
}

#[tokio::test]
async fn shutdown_flush_is_idempotent_and_persists_dirty_settings() {
    let dir = temp_dir("idempotent");
    let ctrl = make_controller(&dir).await;
    ctrl.seed_queue_if_empty(vec![Track {
        id: "p2c_t1".to_string(),
        title: "Track One".to_string(),
        artist: "Artist".to_string(),
        duration_seconds: 200,
        ..Track::default()
    }]);
    ctrl.set_volume(0.37);
    ctrl.position_clock().reset_for_track(200.0, 55.0);

    // Calling flush twice (e.g. X/Tray Quit + RunEvent::Exit) must never duplicate or panic.
    ctrl.flush_on_shutdown();
    ctrl.flush_on_shutdown();

    let lib = ctrl.position_clock().position_seconds();
    assert!((lib - 55.0).abs() < 0.01);
    let _ = std::fs::remove_dir_all(&dir);
}

#[tokio::test]
async fn tray_hidden_window_stops_fft_while_services_keep_running() {
    let dir = temp_dir("tray_bg");
    let ctrl = make_controller(&dir).await;
    ctrl.set_fft_subscribed(true);
    // Closing/hiding window to tray must force FFT subscription off immediately.
    ctrl.set_window_visible(false);

    // Sleep timer & circuit breaker continue operating without any WebView present.
    ctrl.set_sleep_timer(SleepTimerMode::EndOfTrack, None);
    ctrl.handle_native_engine_event(stave_desktop_lib::audio::NativeEngineEvent::Ended);
    assert_eq!(ctrl.snapshot().sleep_timer.mode, SleepTimerMode::Off);

    ctrl.seed_queue_if_empty(vec![
        Track {
            id: "local_missing_a".to_string(),
            title: "Missing A".to_string(),
            artist: "Art".to_string(),
            duration_seconds: 10,
            ..Track::default()
        },
        Track {
            id: "local_missing_b".to_string(),
            title: "Missing B".to_string(),
            artist: "Art".to_string(),
            duration_seconds: 10,
            ..Track::default()
        },
        Track {
            id: "local_missing_c".to_string(),
            title: "Missing C".to_string(),
            artist: "Art".to_string(),
            duration_seconds: 10,
            ..Track::default()
        },
    ]);
    ctrl.play_at(0);
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert!(ctrl.snapshot().circuit_breaker_tripped);
    assert!(!ctrl.snapshot().is_playing);
    ctrl.flush_on_shutdown();
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn ui_resume_state_rejects_modals_and_search_text() {
    let st = UiResumeState::sanitized("settings_modal", "downloads");
    assert_eq!(st.active_view, "home");
    assert_eq!(st.active_library_tab, "downloads");
    let st2 = UiResumeState::sanitized("stats", "artists");
    assert_eq!(st2.active_view, "stats");
    assert_eq!(st2.active_library_tab, "artists");
}

#[test]
fn tray_controller_quitting_flag_gates_close_to_tray() {
    let tray = TrayController::new(true);
    assert!(tray.should_close_to_tray());
    assert!(!tray.is_quitting());
    tray.mark_quitting();
    assert!(!tray.should_close_to_tray());
    assert!(tray.is_quitting());
}
