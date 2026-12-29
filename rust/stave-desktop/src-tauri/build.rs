use std::collections::HashMap;
use std::fs;
use std::path::PathBuf;

fn parse_properties_file(path: &PathBuf) -> HashMap<String, String> {
    let mut map = HashMap::new();
    let Ok(content) = fs::read_to_string(path) else {
        return map;
    };
    for line in content.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') || trimmed.starts_with('!') {
            continue;
        }
        if let Some((k, v)) = trimmed.split_once('=') {
            let key = k.trim();
            let val = v.trim();
            if !key.is_empty() && !val.is_empty() {
                map.insert(key.to_string(), val.to_string());
            }
        }
    }
    map
}

fn resolve_key(props: &HashMap<String, String>, primary: &str, legacy: &str) -> Option<String> {
    for name in [primary, legacy] {
        if let Ok(v) = std::env::var(name) {
            let trimmed = v.trim();
            if !trimmed.is_empty() {
                return Some(trimmed.to_string());
            }
        }
        if let Some(v) = props.get(name) {
            let trimmed = v.trim();
            if !trimmed.is_empty() {
                return Some(trimmed.to_string());
            }
        }
    }
    None
}

fn main() {
    println!("cargo:rerun-if-env-changed=STAVE_PARTY_SUPABASE_URL");
    println!("cargo:rerun-if-env-changed=STAVE_PARTY_SUPABASE_ANON_KEY");
    println!("cargo:rerun-if-env-changed=SONORA_PARTY_SUPABASE_URL");
    println!("cargo:rerun-if-env-changed=SONORA_PARTY_SUPABASE_ANON_KEY");
    println!("cargo:rerun-if-env-changed=STAVE_DESKTOP_UPDATE_URL");

    let local_props_path = PathBuf::from("../../../local.properties");
    println!("cargo:rerun-if-changed={}", local_props_path.display());
    let props = parse_properties_file(&local_props_path);

    if let Some(url) = resolve_key(
        &props,
        "STAVE_PARTY_SUPABASE_URL",
        "SONORA_PARTY_SUPABASE_URL",
    ) {
        println!("cargo:rustc-env=STAVE_PARTY_SUPABASE_URL={url}");
    }
    if let Some(key) = resolve_key(
        &props,
        "STAVE_PARTY_SUPABASE_ANON_KEY",
        "SONORA_PARTY_SUPABASE_ANON_KEY",
    ) {
        println!("cargo:rustc-env=STAVE_PARTY_SUPABASE_ANON_KEY={key}");
    }
    if let Some(update_url) = resolve_key(
        &props,
        "STAVE_DESKTOP_UPDATE_URL",
        "SONORA_DESKTOP_UPDATE_URL",
    ) {
        println!("cargo:rustc-env=STAVE_DESKTOP_UPDATE_URL={update_url}");
    }

    tauri_build::build();
}
