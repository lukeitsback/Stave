pub mod audio;
pub mod commands;
pub mod discord_rpc;
pub mod downloads;
pub mod gpu_compositing;
pub mod i18n;
pub mod party;
pub mod playback;
pub mod proxy;
pub mod single_instance;
pub mod smtc;
pub mod tray;
pub mod updater;
pub mod webview_memory;
pub mod window_state;
pub mod youtube_auth;

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use stave_core::{
    CatalogClient, DiagnosticsBuffer, LibraryStore, LrcLibClient, PlaylistUrlClient, StreamResolver,
};
use tauri::Manager;

use crate::commands::AppState;
use crate::discord_rpc::DiscordRpcController;
use crate::downloads::DownloadManager;
use crate::party::PartyManager;
use crate::playback::controller::{PlaybackController, PlaybackControllerDeps};
use crate::proxy::start_loopback_proxy;
use crate::smtc::SmtcController;
use crate::tray::TrayController;

const DIAGNOSTICS_CAPACITY: usize = 300;

fn resolve_data_dir(app: &tauri::App) -> Result<PathBuf, Box<dyn std::error::Error>> {
    if let Ok(raw) = std::env::var("STAVE_DATA_DIR") {
        let trimmed = raw.trim();
        if !trimmed.is_empty() {
            return Ok(PathBuf::from(trimmed));
        }
    }
    Ok(app.path().app_data_dir()?)
}

pub fn run() {
    let early_data_dir = single_instance::resolve_early_data_dir();
    let instance_key = single_instance::instance_key_for_dir(&early_data_dir);
    let _single_instance_guard = match single_instance::acquire(&instance_key) {
        single_instance::InstanceAcquireResult::Primary(guard) => guard,
        single_instance::InstanceAcquireResult::SecondarySignaled => return,
    };

    let gpu_compositing_disabled_this_session =
        gpu_compositing::apply_startup_browser_arg(&early_data_dir);

    let was_minimized = Arc::new(AtomicBool::new(false));
    let was_minimized_for_events = Arc::clone(&was_minimized);

    let builder = tauri::Builder::default()
        .setup(move |app| {
            let rt_handle = tauri::async_runtime::handle().inner().clone();
            let data_dir = resolve_data_dir(app)?;
            let local_covers_dir = data_dir.join("local_covers");
            let backup_media_dir = data_dir.join("backup_media");
            let downloads_dir = data_dir.join("downloads");
            std::fs::create_dir_all(&data_dir)?;
            std::fs::create_dir_all(&local_covers_dir)?;
            std::fs::create_dir_all(&backup_media_dir)?;
            std::fs::create_dir_all(&downloads_dir)?;
            updater::cleanup_partial_updates(&data_dir);

            let db_path = data_dir.join("stave_library.sqlite3");
            let library = Arc::new(
                LibraryStore::open(&db_path)
                    .map_err(|e| format!("failed to open library database: {e}"))?,
            );

            let diagnostics = Arc::new(DiagnosticsBuffer::new(DIAGNOSTICS_CAPACITY));
            let smtc = Arc::new(SmtcController::with_diagnostics(Arc::clone(&diagnostics)));
            let catalog = Arc::new(
                CatalogClient::with_defaults(Arc::clone(&diagnostics))
                    .map_err(|e| format!("failed to initialize catalog client: {e}"))?,
            );
            let playlist_url = Arc::new(
                PlaylistUrlClient::with_defaults(Arc::clone(&diagnostics))
                    .map_err(|e| format!("failed to initialize playlist url client: {e}"))?,
            );
            let resolver = Arc::new(
                StreamResolver::with_defaults(Arc::clone(&diagnostics))
                    .map_err(|e| format!("failed to initialize stream resolver: {e}"))?,
            );
            let lyrics = Arc::new(
                LrcLibClient::with_defaults(Arc::clone(&diagnostics))
                    .map_err(|e| format!("failed to initialize lyrics client: {e}"))?,
            );

            let (_port, proxy, _proxy_task) = tauri::async_runtime::block_on(start_loopback_proxy(
                Arc::clone(&library),
                local_covers_dir.clone(),
                backup_media_dir.clone(),
            ))
            .map_err(|e| format!("failed to start loopback proxy: {e}"))?;

            let initial_settings = library.get_desktop_settings().unwrap_or_default();
            let initial_locale = i18n::resolve_native_locale(&initial_settings.language);
            let native_locale = Arc::new(i18n::NativeLocaleState::new(initial_locale));
            let discord_rpc = DiscordRpcController::new_with_locale(
                initial_settings.discord_rpc_enabled,
                Arc::clone(&native_locale),
            );
            if let Err(err) = youtube_auth::hydrate_resolver_from_keyring(&resolver) {
                diagnostics.log("auth", &format!("Keyring YouTube auth skipped: {err}"));
            }
            let tray = Arc::new(TrayController::new_with_locale(
                initial_settings.close_to_tray,
                Arc::clone(&native_locale),
            ));
            let tray_for_setup = Arc::clone(&tray);
            let diagnostics_for_tray = Arc::clone(&diagnostics);
            let party = Arc::new(PartyManager::new(
                rt_handle.clone(),
                Arc::clone(&diagnostics),
            ));
            party.set_app_handle(app.handle().clone());
            let downloads = Arc::new(
                DownloadManager::new(
                    downloads_dir,
                    Arc::clone(&resolver),
                    Arc::clone(&library),
                    Arc::clone(&diagnostics),
                )
                .map_err(|e| format!("failed to initialize download manager: {e}"))?,
            );
            downloads.set_app_handle(app.handle().clone());

            let playback = PlaybackController::new(PlaybackControllerDeps {
                rt_handle: rt_handle.clone(),
                library: Arc::clone(&library),
                catalog: Arc::clone(&catalog),
                resolver: Arc::clone(&resolver),
                proxy: Arc::clone(&proxy),
                downloads: Arc::clone(&downloads),
                diagnostics: Arc::clone(&diagnostics),
                smtc: Arc::clone(&smtc),
                tray: Arc::clone(&tray),
                discord_rpc: Arc::clone(&discord_rpc),
                party: Arc::clone(&party),
                data_dir: data_dir.clone(),
                allow_insecure_for_tests: false,
                headless_audio_for_tests: false,
            });
            playback.set_app_handle(app.handle().clone());
            playback.start_background_loop();
            {
                let pb_for_party = Arc::clone(&playback);
                party.set_state_listener(Arc::new(move |next| {
                    pb_for_party.on_party_state_update(next);
                }));
            }

            let app_state = AppState {
                catalog,
                playlist_url,
                resolver,
                lyrics,
                library,
                diagnostics,
                proxy,
                smtc: Arc::clone(&smtc),
                tray,
                party,
                downloads,
                discord_rpc,
                playback: Arc::clone(&playback),
                native_locale,
                data_dir: data_dir.clone(),
                gpu_compositing_disabled_this_session,
                ui_resume_state: std::sync::Mutex::new(window_state::UiResumeState::default()),
                local_covers_dir,
                backup_media_dir,
                genre_cache: std::sync::Mutex::new(std::collections::HashMap::new()),
                playlist_cache: std::sync::Mutex::new(std::collections::HashMap::new()),
            };
            app.manage(app_state);

            if let Err(err) = tray_for_setup.setup(app) {
                diagnostics_for_tray.log("tray", &format!("System tray init skipped: {err}"));
            }

            if let Some(window) = app.get_webview_window("main") {
                window_state::restore_window(&window, &data_dir);
            }
            {
                let pb_for_smtc = Arc::clone(&playback);
                let app_for_show = app.handle().clone();
                let instance_key_for_smtc = instance_key.clone();
                smtc.start_invisible_host(
                    &instance_key_for_smtc,
                    Arc::new(move |cmd| {
                        pb_for_smtc.handle_smtc_command(cmd);
                    }),
                    Arc::new(move || {
                        tray::show_main_window(&app_for_show);
                    }),
                );
            }
            Ok(())
        })
        .on_window_event(move |window, event| {
            if window.label() != "main" {
                return;
            }
            match event {
                tauri::WindowEvent::CloseRequested { api, .. } => {
                    if let Ok(data_dir) = std::env::var("STAVE_DATA_DIR")
                        .ok()
                        .filter(|s| !s.trim().is_empty())
                        .map(PathBuf::from)
                        .ok_or(())
                        .or_else(|_| window.app_handle().path().app_data_dir())
                    {
                        if let Some(webview_win) = window.app_handle().get_webview_window("main") {
                            window_state::capture_and_save_window(&webview_win, &data_dir);
                        }
                    }
                    if let Some(state) = window.app_handle().try_state::<AppState>() {
                        if state.tray.should_close_to_tray() {
                            api.prevent_close();
                            state.library.maintenance_checkpoint();
                            state.playback.set_window_visible(false);
                            was_minimized_for_events.store(false, Ordering::Relaxed);
                            tray::destroy_main_to_tray(window.app_handle());
                        } else {
                            state.tray.mark_quitting();
                            state.playback.flush_on_shutdown();
                            state.smtc.shutdown();
                            window.app_handle().exit(0);
                        }
                    }
                }
                tauri::WindowEvent::Resized(_) | tauri::WindowEvent::Moved(_) => {
                    if let Some(webview_win) = window.app_handle().get_webview_window("main") {
                        if matches!(event, tauri::WindowEvent::Resized(_)) {
                            let minimized = webview_win.is_minimized().unwrap_or(false);
                            let prev = was_minimized_for_events.swap(minimized, Ordering::Relaxed);
                            if !prev && minimized {
                                webview_memory::set_low_memory(&webview_win);
                                if let Some(state) = window.app_handle().try_state::<AppState>() {
                                    state.playback.set_window_visible(false);
                                    state.library.maintenance_checkpoint();
                                }
                            } else if prev && !minimized {
                                webview_memory::set_normal_memory(&webview_win);
                                if let Some(state) = window.app_handle().try_state::<AppState>() {
                                    state.playback.set_window_visible(true);
                                }
                            }
                        }
                        if let Ok(data_dir) = std::env::var("STAVE_DATA_DIR")
                            .ok()
                            .filter(|s| !s.trim().is_empty())
                            .map(PathBuf::from)
                            .ok_or(())
                            .or_else(|_| window.app_handle().path().app_data_dir())
                        {
                            window_state::capture_and_save_window(&webview_win, &data_dir);
                        }
                    }
                }
                _ => {}
            }
        });

    #[cfg(any(debug_assertions, feature = "e2e"))]
    let builder = builder.invoke_handler(tauri::generate_handler![
        commands::search_catalog,
        commands::get_genre_overview,
        commands::get_catalog_playlist,
        commands::get_album_tracks,
        commands::resolve_album_tracks,
        commands::get_artist_top_tracks,
        commands::get_artist_details,
        commands::get_track_radio,
        commands::toggle_save_album,
        commands::record_track_play,
        commands::fetch_track_lyrics,
        commands::update_playback_state,
        commands::get_proxy_diagnostics,
        commands::get_home_feed,
        commands::get_library_snapshot,
        commands::get_playback_session,
        commands::save_playback_session,
        commands::toggle_like_track,
        commands::create_playlist,
        commands::rename_playlist,
        commands::delete_playlist,
        commands::add_track_to_playlist,
        commands::remove_track_from_playlist,
        commands::reorder_playlist_track,
        commands::clear_recently_played,
        commands::pick_and_add_local_folder,
        commands::remove_local_folder,
        commands::rescan_local_folders,
        commands::pick_and_export_backup,
        commands::pick_and_import_backup,
        commands::pick_and_import_playlist_file,
        commands::inspect_playlist_url,
        commands::import_playlist_from_preview,
        commands::save_desktop_settings,
        commands::sync_native_locale,
        commands::playback_get_snapshot,
        commands::playback_play_track,
        commands::playback_play_at,
        commands::playback_toggle_play,
        commands::playback_play,
        commands::playback_pause,
        commands::playback_stop,
        commands::playback_next,
        commands::playback_previous,
        commands::playback_seek,
        commands::playback_set_volume,
        commands::playback_toggle_mute,
        commands::playback_toggle_shuffle,
        commands::playback_cycle_repeat,
        commands::playback_play_next,
        commands::playback_add_to_queue,
        commands::playback_move_queue_item,
        commands::playback_remove_queue_item,
        commands::playback_clear_upcoming,
        commands::playback_seed_queue_if_empty,
        commands::playback_start_radio,
        commands::playback_retry_stream,
        commands::playback_set_playback_rate,
        commands::playback_cycle_speed,
        commands::playback_set_eq,
        commands::playback_set_loudness,
        commands::playback_set_autoplay,
        commands::playback_set_audio_quality,
        commands::playback_set_sleep_timer,
        commands::party_get_state,
        commands::party_create_room,
        commands::party_join_room,
        commands::party_leave_room,
        commands::party_add_track,
        commands::party_play_track_now,
        commands::party_play_queue_item,
        commands::party_remove_track,
        commands::party_move_track,
        commands::party_toggle_play_pause,
        commands::party_stop,
        commands::party_next,
        commands::party_previous,
        commands::party_set_permissions,
        commands::party_set_listen_along,
        commands::party_sync_host_playback,
        commands::record_listening_event,
        commands::get_listening_stats,
        commands::get_daily_mixes,
        commands::download_track,
        commands::remove_downloaded_track,
        commands::clear_all_downloads,
        commands::list_downloaded_tracks,
        commands::pick_and_set_playlist_cover,
        commands::clear_playlist_cover,
        commands::pick_and_export_playlist_m3u,
        commands::get_recent_searches,
        commands::save_recent_search,
        commands::remove_recent_search,
        commands::clear_recent_searches,
        commands::get_youtube_auth_status,
        commands::save_youtube_auth,
        commands::clear_youtube_auth,
        commands::check_desktop_update,
        commands::download_and_install_desktop_update,
        commands::toggle_follow_artist,
        commands::get_gpu_compositing_setting,
        commands::set_gpu_compositing_setting,
        commands::playback_set_fft_subscription,
        commands::get_ui_resume_state,
        commands::set_ui_resume_state,
        commands::list_active_downloads,
        commands::report_ui_reopen_phase,
        commands::trigger_403_recovery_test,
    ]);

    #[cfg(not(any(debug_assertions, feature = "e2e")))]
    let builder = builder.invoke_handler(tauri::generate_handler![
        commands::search_catalog,
        commands::get_genre_overview,
        commands::get_catalog_playlist,
        commands::get_album_tracks,
        commands::resolve_album_tracks,
        commands::get_artist_top_tracks,
        commands::get_artist_details,
        commands::get_track_radio,
        commands::toggle_save_album,
        commands::record_track_play,
        commands::fetch_track_lyrics,
        commands::update_playback_state,
        commands::get_proxy_diagnostics,
        commands::get_home_feed,
        commands::get_library_snapshot,
        commands::get_playback_session,
        commands::save_playback_session,
        commands::toggle_like_track,
        commands::create_playlist,
        commands::rename_playlist,
        commands::delete_playlist,
        commands::add_track_to_playlist,
        commands::remove_track_from_playlist,
        commands::reorder_playlist_track,
        commands::clear_recently_played,
        commands::pick_and_add_local_folder,
        commands::remove_local_folder,
        commands::rescan_local_folders,
        commands::pick_and_export_backup,
        commands::pick_and_import_backup,
        commands::pick_and_import_playlist_file,
        commands::inspect_playlist_url,
        commands::import_playlist_from_preview,
        commands::save_desktop_settings,
        commands::sync_native_locale,
        commands::playback_get_snapshot,
        commands::playback_play_track,
        commands::playback_play_at,
        commands::playback_toggle_play,
        commands::playback_play,
        commands::playback_pause,
        commands::playback_stop,
        commands::playback_next,
        commands::playback_previous,
        commands::playback_seek,
        commands::playback_set_volume,
        commands::playback_toggle_mute,
        commands::playback_toggle_shuffle,
        commands::playback_cycle_repeat,
        commands::playback_play_next,
        commands::playback_add_to_queue,
        commands::playback_move_queue_item,
        commands::playback_remove_queue_item,
        commands::playback_clear_upcoming,
        commands::playback_seed_queue_if_empty,
        commands::playback_start_radio,
        commands::playback_retry_stream,
        commands::playback_set_playback_rate,
        commands::playback_cycle_speed,
        commands::playback_set_eq,
        commands::playback_set_loudness,
        commands::playback_set_autoplay,
        commands::playback_set_audio_quality,
        commands::playback_set_sleep_timer,
        commands::party_get_state,
        commands::party_create_room,
        commands::party_join_room,
        commands::party_leave_room,
        commands::party_add_track,
        commands::party_play_track_now,
        commands::party_play_queue_item,
        commands::party_remove_track,
        commands::party_move_track,
        commands::party_toggle_play_pause,
        commands::party_stop,
        commands::party_next,
        commands::party_previous,
        commands::party_set_permissions,
        commands::party_set_listen_along,
        commands::party_sync_host_playback,
        commands::record_listening_event,
        commands::get_listening_stats,
        commands::get_daily_mixes,
        commands::download_track,
        commands::remove_downloaded_track,
        commands::clear_all_downloads,
        commands::list_downloaded_tracks,
        commands::pick_and_set_playlist_cover,
        commands::clear_playlist_cover,
        commands::pick_and_export_playlist_m3u,
        commands::get_recent_searches,
        commands::save_recent_search,
        commands::remove_recent_search,
        commands::clear_recent_searches,
        commands::get_youtube_auth_status,
        commands::save_youtube_auth,
        commands::clear_youtube_auth,
        commands::check_desktop_update,
        commands::download_and_install_desktop_update,
        commands::toggle_follow_artist,
        commands::get_gpu_compositing_setting,
        commands::set_gpu_compositing_setting,
        commands::playback_set_fft_subscription,
        commands::get_ui_resume_state,
        commands::set_ui_resume_state,
        commands::list_active_downloads,
        commands::report_ui_reopen_phase,
    ]);

    match builder.build(tauri::generate_context!()) {
        Ok(app) => {
            app.run(|app_handle, event| match event {
                tauri::RunEvent::ExitRequested { api, code, .. } => {
                    let quitting = app_handle
                        .try_state::<AppState>()
                        .map(|s| s.tray.is_quitting())
                        .unwrap_or(true);
                    if code.is_none() && !quitting {
                        api.prevent_exit();
                    }
                }
                tauri::RunEvent::Exit => {
                    if let Some(state) = app_handle.try_state::<AppState>() {
                        state.playback.flush_on_shutdown();
                        state.smtc.shutdown();
                    }
                }
                _ => {}
            });
        }
        Err(err) => {
            eprintln!("error running Stave Desktop: {err}");
        }
    }
}
