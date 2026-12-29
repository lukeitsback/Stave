use serde::Deserialize;
use serde_json::Value;
use stave_core::{ListeningEventKind, Track};
use stave_desktop_lib::playback::queue::{
    build_shuffle_order_with_rng, classify_listening_event, evaluate_party_guest_sync,
    is_prefetch_fresh, resolve_end_of_queue_action, should_prefetch_next, EndOfQueueAction,
    NextReason, PartySyncDecision, PartySyncInput, PrevAction, QueueState, RepeatMode,
    SleepTimerMode, SleepTimerState, PARTY_HOST_HEARTBEAT_MS, PREFETCH_TTL_MS,
};

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct QueueSnap {
    queue_ids: Vec<String>,
    current_index: i32,
    shuffle_enabled: bool,
    repeat_mode: RepeatMode,
    shuffle_order: Vec<i32>,
    shuffle_cursor: i32,
}

fn make_track(id: &str) -> Track {
    Track {
        id: id.to_string(),
        title: format!("Title {id}"),
        artist: format!("Artist {id}"),
        album: format!("Album {id}"),
        duration_seconds: 200,
        ..Track::default()
    }
}

fn to_queue_state(s: &QueueSnap) -> QueueState {
    QueueState {
        queue: s.queue_ids.iter().map(|id| make_track(id)).collect(),
        current_index: s.current_index,
        shuffle_enabled: s.shuffle_enabled,
        repeat_mode: s.repeat_mode,
        shuffle_order: s.shuffle_order.clone(),
        shuffle_cursor: s.shuffle_cursor,
    }
}

fn assert_snap_eq(actual: &QueueState, expected: &QueueSnap, label: &str) {
    let ids: Vec<String> = actual.queue.iter().map(|t| t.id.clone()).collect();
    assert_eq!(ids, expected.queue_ids, "{label}: queueIds");
    assert_eq!(
        actual.current_index, expected.current_index,
        "{label}: currentIndex"
    );
    assert_eq!(
        actual.shuffle_enabled, expected.shuffle_enabled,
        "{label}: shuffleEnabled"
    );
    assert_eq!(
        actual.repeat_mode, expected.repeat_mode,
        "{label}: repeatMode"
    );
    assert_eq!(
        actual.shuffle_order, expected.shuffle_order,
        "{label}: shuffleOrder"
    );
    assert_eq!(
        actual.shuffle_cursor, expected.shuffle_cursor,
        "{label}: shuffleCursor"
    );
}

fn load_fixture() -> Value {
    let raw = include_str!("fixtures/playback_golden.json");
    serde_json::from_str(raw).expect("valid golden fixture json")
}

#[test]
fn golden_queue_cases() {
    let fixture = load_fixture();
    let qc = &fixture["queueCases"];

    for case in qc["cycleRepeat"].as_array().unwrap() {
        let input: RepeatMode = serde_json::from_value(case["input"].clone()).unwrap();
        let expected: RepeatMode = serde_json::from_value(case["expected"].clone()).unwrap();
        assert_eq!(input.cycle(), expected);
    }

    for case in qc["insertPlayNext"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let initial: QueueSnap = serde_json::from_value(case["initial"].clone()).unwrap();
        let expected: QueueSnap = serde_json::from_value(case["expected"].clone()).unwrap();
        let track_id = case["trackId"].as_str().unwrap();
        let actual = to_queue_state(&initial).insert_play_next(make_track(track_id));
        assert_snap_eq(&actual, &expected, name);
    }

    for case in qc["appendToQueue"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let initial: QueueSnap = serde_json::from_value(case["initial"].clone()).unwrap();
        let expected: QueueSnap = serde_json::from_value(case["expected"].clone()).unwrap();
        let track_id = case["trackId"].as_str().unwrap();
        let actual = to_queue_state(&initial).append_to_queue(make_track(track_id));
        assert_snap_eq(&actual, &expected, name);
    }

    for case in qc["moveQueueItem"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let initial: QueueSnap = serde_json::from_value(case["initial"].clone()).unwrap();
        let expected: QueueSnap = serde_json::from_value(case["expected"].clone()).unwrap();
        let from = case["fromIndex"].as_i64().unwrap() as i32;
        let to = case["toIndex"].as_i64().unwrap() as i32;
        let actual = to_queue_state(&initial).move_item(from, to);
        assert_snap_eq(&actual, &expected, name);
    }

    for case in qc["removeQueueItem"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let initial: QueueSnap = serde_json::from_value(case["initial"].clone()).unwrap();
        let expected_state: QueueSnap =
            serde_json::from_value(case["expectedState"].clone()).unwrap();
        let expected_removed = case["expectedRemovedCurrent"].as_bool().unwrap();
        let idx = case["index"].as_i64().unwrap() as i32;
        let (actual, removed_current) = to_queue_state(&initial).remove_item(idx);
        assert_eq!(removed_current, expected_removed, "{name}: removedCurrent");
        assert_snap_eq(&actual, &expected_state, name);
        if let Some(fb) = case["expectedFallbackIndex"].as_i64() {
            assert_eq!(
                QueueState::remove_fallback_index(initial.current_index, actual.queue.len()),
                fb as i32,
                "{name}: fallbackIndex"
            );
        }
    }

    for case in qc["clearUpcomingQueue"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let initial: QueueSnap = serde_json::from_value(case["initial"].clone()).unwrap();
        let expected: QueueSnap = serde_json::from_value(case["expected"].clone()).unwrap();
        let actual = to_queue_state(&initial).clear_upcoming();
        assert_snap_eq(&actual, &expected, name);
    }

    for case in qc["prevAction"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let state: QueueSnap = serde_json::from_value(case["state"].clone()).unwrap();
        let current_time = case["currentTime"].as_f64().unwrap();
        let exp_action = case["expected"]["action"].as_str().unwrap();
        let exp_idx = case["expected"]["targetIndex"].as_i64().unwrap() as i32;
        let actual = to_queue_state(&state).resolve_prev_action(current_time);
        match (actual, exp_action) {
            (PrevAction::SeekZero { target_index }, "seekZero")
            | (PrevAction::PlayIndex { target_index }, "playIndex") => {
                assert_eq!(target_index, exp_idx, "{name}: targetIndex");
            }
            (PrevAction::None, "none") => assert_eq!(-1, exp_idx),
            (other, exp) => panic!("{name}: expected {exp}, got {other:?}"),
        }
    }

    for case in qc["nextAction"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let state: QueueSnap = serde_json::from_value(case["state"].clone()).unwrap();
        let reason = match case["reason"].as_str().unwrap() {
            "auto" => NextReason::Auto,
            _ => NextReason::Manual,
        };
        let expected = case["expected"].as_i64().unwrap() as i32;
        assert_eq!(
            to_queue_state(&state).resolve_next_index(reason),
            expected,
            "{name}"
        );
    }
}

#[test]
fn golden_shuffle_cases() {
    let fixture = load_fixture();
    let sc = &fixture["shuffleCases"];

    for case in sc["buildDeterministic"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let len = case["length"].as_u64().unwrap() as usize;
        let cur = case["currentIndex"].as_i64().unwrap() as i32;
        let seq: Vec<f64> = serde_json::from_value(case["rngSeq"].clone()).unwrap();
        let exp_order: Vec<i32> =
            serde_json::from_value(case["expected"]["order"].clone()).unwrap();
        let exp_cursor = case["expected"]["cursor"].as_i64().unwrap() as i32;
        let mut i = 0usize;
        let (order, cursor) = build_shuffle_order_with_rng(len, cur, || {
            let v = seq[i % seq.len()];
            i += 1;
            v
        });
        assert_eq!(order, exp_order, "{name}: order");
        assert_eq!(cursor, exp_cursor, "{name}: cursor");
    }

    for case in sc["toggleMidQueue"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let ids: Vec<String> = serde_json::from_value(case["ids"].clone()).unwrap();
        let cur = case["currentIndex"].as_i64().unwrap() as i32;
        let exp_order: Vec<i32> = serde_json::from_value(case["expectedOrder"].clone()).unwrap();
        let exp_cursor = case["expectedCursor"].as_i64().unwrap() as i32;
        if let Some(seq_val) = case.get("rngSeq") {
            let seq: Vec<f64> = serde_json::from_value(seq_val.clone()).unwrap();
            let mut i = 0usize;
            let (order, cursor) = build_shuffle_order_with_rng(ids.len(), cur, || {
                let v = seq[i % seq.len()];
                i += 1;
                v
            });
            assert_eq!(order, exp_order, "{name}: order");
            assert_eq!(cursor, exp_cursor, "{name}: cursor");
        } else {
            let mut qs = QueueState {
                queue: ids.iter().map(|id| make_track(id)).collect(),
                current_index: cur,
                shuffle_enabled: false,
                ..QueueState::default()
            };
            qs.set_linear_order();
            assert_eq!(qs.shuffle_order, exp_order, "{name}: order");
            assert_eq!(qs.shuffle_cursor, exp_cursor, "{name}: cursor");
        }
    }

    for case in sc["mutationsWhileShuffled"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let initial: QueueSnap = serde_json::from_value(case["initial"].clone()).unwrap();
        let expected: QueueSnap = serde_json::from_value(case["expected"].clone()).unwrap();
        let base = to_queue_state(&initial);
        let actual = match case["op"].as_str().unwrap() {
            "insertPlayNext" => {
                base.insert_play_next(make_track(case["trackId"].as_str().unwrap()))
            }
            "appendToQueue" => base.append_to_queue(make_track(case["trackId"].as_str().unwrap())),
            "removeQueueItem" => base.remove_item(case["index"].as_i64().unwrap() as i32).0,
            other => panic!("unknown op {other}"),
        };
        assert_snap_eq(&actual, &expected, name);
    }

    for case in sc["boundaries"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let snap: QueueSnap = serde_json::from_value(case["state"].clone()).unwrap();
        let st = to_queue_state(&snap);
        if let Some(exp) = case.get("expectedPrev").and_then(Value::as_i64) {
            assert_eq!(st.resolve_prev_index(), exp as i32, "{name}: prev");
        }
        if let Some(exp) = case.get("expectedNextAuto").and_then(Value::as_i64) {
            assert_eq!(
                st.resolve_next_index(NextReason::Auto),
                exp as i32,
                "{name}: nextAuto"
            );
        }
        if let Some(exp) = case.get("expectedNextManual").and_then(Value::as_i64) {
            assert_eq!(
                st.resolve_next_index(NextReason::Manual),
                exp as i32,
                "{name}: nextManual"
            );
        }
        let exp_up: Vec<i32> = serde_json::from_value(case["expectedUpcoming"].clone()).unwrap();
        assert_eq!(st.get_upcoming_indices(), exp_up, "{name}: upcoming");
    }
}

#[test]
fn golden_sleep_timer_cases() {
    let fixture = load_fixture();
    let st = &fixture["sleepTimerCases"];

    for case in st["startClamping"].as_array().unwrap() {
        let mins = case["inputMinutes"].as_f64().unwrap_or(f64::NAN);
        let expected: SleepTimerState = serde_json::from_value(case["expected"].clone()).unwrap();
        assert_eq!(SleepTimerState::start_duration_f64(mins), expected);
    }

    for case in st["durationFadeSequence"].as_array().unwrap() {
        let rem = case["inputRemaining"].as_u64().unwrap() as u32;
        let expected_next: SleepTimerState = serde_json::from_value(case["next"].clone()).unwrap();
        let expected_expired = case["expired"].as_bool().unwrap();
        let expected_factor = case["tempVolumeFactor"].as_f64().unwrap();
        let expected_fmt = case["formatted"].as_str().unwrap();

        let state = SleepTimerState {
            mode: SleepTimerMode::Duration,
            remaining_seconds: rem,
            selected_minutes: Some(1),
        };
        let (next, expired, factor) = state.tick();
        assert_eq!(next, expected_next, "rem={rem}");
        assert_eq!(expired, expected_expired, "rem={rem} expired");
        assert!((factor - expected_factor).abs() < 1e-6, "rem={rem} factor");
        assert_eq!(next.format_remaining(), expected_fmt, "rem={rem} fmt");
    }

    let eot = SleepTimerState::start_end_of_track();
    assert_eq!(
        eot.format_remaining(),
        "stave_i18n:rust.playback.sleepEndOfTrackShort"
    );
    let (eot_next, eot_exp, _) = eot.tick();
    assert_eq!(eot_next, eot);
    assert!(!eot_exp);

    let off = SleepTimerState::off();
    let (off_next, off_exp, off_fade) = off.tick();
    assert_eq!(off_next, off);
    assert!(!off_exp);
    assert_eq!(off_fade, 1.0);
    assert_eq!(off.format_remaining(), "");

    let tc_before: SleepTimerState =
        serde_json::from_value(st["trackChangePreservesDuration"]["before"].clone()).unwrap();
    let (tc_next, tc_exp, _) = tc_before.tick();
    let exp_after: SleepTimerState =
        serde_json::from_value(st["trackChangePreservesDuration"]["afterNextTick"]["next"].clone())
            .unwrap();
    assert_eq!(tc_next, exp_after);
    assert!(!tc_exp);
}

#[test]
fn golden_stats_cases() {
    let fixture = load_fixture();
    for case in fixture["statsCases"]["thresholds"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let listened = case["listenedSeconds"].as_f64().unwrap();
        let dur = case["durationSeconds"].as_f64().unwrap();
        let ended = case["endedNaturally"].as_bool().unwrap();
        let is_err = case["isErrorSkip"].as_bool().unwrap();
        let expected = match case["expected"].as_str() {
            Some("complete") => Some(ListeningEventKind::Complete),
            Some("partial") => Some(ListeningEventKind::Partial),
            Some("skip") => Some(ListeningEventKind::Skip),
            None => None,
            Some(other) => panic!("unexpected kind {other}"),
        };
        assert_eq!(
            classify_listening_event(listened, dur, ended, is_err),
            expected,
            "{name}"
        );
    }
}

#[test]
fn golden_autoplay_and_prefetch_cases() {
    let fixture = load_fixture();
    let ap = &fixture["autoplayPrefetchCases"];
    assert_eq!(ap["prefetchTtlMs"].as_u64().unwrap(), PREFETCH_TTL_MS);

    for case in ap["ttlChecks"].as_array().unwrap() {
        let age = case["ageMs"].as_u64().unwrap();
        let expected = case["expectedFresh"].as_bool().unwrap();
        assert_eq!(is_prefetch_fresh(age), expected, "age={age}");
    }

    for case in ap["prefetchTriggers"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let inp = &case["input"];
        let repeat: RepeatMode = serde_json::from_value(inp["repeatMode"].clone()).unwrap();
        let actual = should_prefetch_next(
            inp["isPlaying"].as_bool().unwrap(),
            repeat,
            inp["duration"].as_f64().unwrap(),
            inp["currentTime"].as_f64().unwrap(),
            inp["currentIndex"].as_i64().unwrap() as i32,
            inp["nextIdx"].as_i64().unwrap() as i32,
        );
        assert_eq!(actual, case["expected"].as_bool().unwrap(), "{name}");
    }

    for case in ap["endOfQueueAutoplay"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let actual = resolve_end_of_queue_action(
            case["autoplayEnabled"].as_bool().unwrap(),
            case["nextIdx"].as_i64().unwrap() as i32,
            case["hasCurrentTrack"].as_bool().unwrap(),
        );
        let expected = match case["expectedAction"].as_str().unwrap() {
            "advanceQueue" => EndOfQueueAction::AdvanceQueue,
            "fetchRadioAndContinue" => EndOfQueueAction::FetchRadioAndContinue,
            "stop" => EndOfQueueAction::Stop,
            other => panic!("unknown action {other}"),
        };
        assert_eq!(actual, expected, "{name}");
    }

    let au = &ap["appendUnique"];
    let mut qs = QueueState {
        queue: serde_json::from_value::<Vec<String>>(au["existingIds"].clone())
            .unwrap()
            .into_iter()
            .map(|id| make_track(&id))
            .collect(),
        current_index: 0,
        shuffle_order: vec![0, 1],
        shuffle_cursor: 0,
        ..QueueState::default()
    };
    let cands: Vec<Track> = serde_json::from_value::<Vec<String>>(au["candidateIds"].clone())
        .unwrap()
        .into_iter()
        .map(|id| make_track(&id))
        .collect();
    let added = qs.append_unique_tracks(cands);
    assert_eq!(added, au["expectedAddedCount"].as_u64().unwrap() as usize);
    let ids: Vec<String> = qs.queue.iter().map(|t| t.id.clone()).collect();
    let exp_ids: Vec<String> = serde_json::from_value(au["expectedQueueIds"].clone()).unwrap();
    assert_eq!(ids, exp_ids);
}

#[test]
fn golden_party_cases() {
    let fixture = load_fixture();
    let pc = &fixture["partyCases"];
    assert_eq!(
        pc["hostHeartbeatIntervalMs"].as_u64().unwrap(),
        PARTY_HOST_HEARTBEAT_MS
    );

    for case in pc["guestSync"].as_array().unwrap() {
        let name = case["name"].as_str().unwrap();
        let input: PartySyncInput = serde_json::from_value(case["input"].clone()).unwrap();
        let expected: PartySyncDecision = serde_json::from_value(case["expected"].clone()).unwrap();
        let actual = evaluate_party_guest_sync(&input);
        assert_eq!(actual.action, expected.action, "{name}: action");
        assert!(
            (actual.effective_rate - expected.effective_rate).abs() < 1e-6,
            "{name}: rate {} vs {}",
            actual.effective_rate,
            expected.effective_rate
        );
        assert_eq!(actual.target_ms, expected.target_ms, "{name}: targetMs");
        assert_eq!(
            actual.fade_factor, expected.fade_factor,
            "{name}: fadeFactor"
        );
        assert_eq!(
            actual.restore_after_ms, expected.restore_after_ms,
            "{name}: restoreAfterMs"
        );
    }
}
