use regex::Regex;
use std::collections::VecDeque;
use std::sync::{Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DiagnosticEntry {
    pub timestamp_unix_ms: u64,
    pub category: String,
    pub message: String,
}

pub struct DiagnosticsBuffer {
    capacity: usize,
    entries: Mutex<VecDeque<DiagnosticEntry>>,
}

fn redaction_rules() -> &'static [(Regex, &'static str)] {
    static RULES: OnceLock<Vec<(Regex, &'static str)>> = OnceLock::new();
    RULES.get_or_init(|| {
        vec![
            (
                Regex::new(r"(?i)(\b(?:set-)?cookie\s*:\s*)[^\r\n]+").expect("cookie header regex"),
                "${1}[REDACTED]",
            ),
            (
                Regex::new(r"(?i)\b(SAPISID(?:1P|3P)?HASH)\s+[A-Za-z0-9._~:/+=-]+")
                    .expect("sapisidhash regex"),
                "${1} [REDACTED]",
            ),
            (
                Regex::new(r"(?i)\bBearer\s+[A-Za-z0-9._~+/-]+=*").expect("bearer regex"),
                "Bearer [REDACTED]",
            ),
            (
                Regex::new(r"(?i)\bBasic\s+[A-Za-z0-9+/=._~-]+").expect("basic auth regex"),
                "Basic [REDACTED]",
            ),
            (
                Regex::new(r"(?i)(\b(?:x-api-key|api[_-]?key|x-auth-token)\s*:\s*)[^\r\n;]+")
                    .expect("api key header regex"),
                "${1}[REDACTED]",
            ),
            (
                Regex::new(r"\beyJ[A-Za-z0-9_-]*\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*")
                    .expect("jwt regex"),
                "[REDACTED_JWT]",
            ),
            (
                Regex::new(
                    r#"(?i)("(?:access_token|refresh_token|id_token|api_key|apikey|x-api-key|authorization|set-cookie|cookie|sapisid|__Secure-3PAPISID|__Secure-1PAPISID|__Secure-3PSIDTS|__Secure-1PSIDTS|__Secure-3PSIDCC|__Secure-1PSIDCC|sidcc|password|secret|token|sig|lsig|signature)"\s*:\s*")((?:\\.|[^"\\])*)(")"#,
                )
                .expect("json secret field regex"),
                "${1}[REDACTED]${3}",
            ),
            (
                Regex::new(
                    r#"(?i)\b(__Secure-3PAPISID|__Secure-1PAPISID|__Secure-3PSIDTS|__Secure-1PSIDTS|__Secure-3PSIDCC|__Secure-1PSIDCC|__Secure-3PSID|__Secure-1PSID|SAPISID|APISID|HSID|SSID|SIDCC|SID|LSID|LOGIN_INFO|VISITOR_INFO1_LIVE)=([^;\s&"']+)"#,
                )
                .expect("bare cookie regex"),
                "${1}=[REDACTED]",
            ),
            (
                Regex::new(
                    r#"(?i)\b(sig|lsig|signature|token|access_token|refresh_token|id_token|api_key|apikey|x-api-key|key|secret|password|ip)=([^&\s;"']+)"#,
                )
                .expect("secret kv regex"),
                "${1}=[REDACTED]",
            ),
            (
                Regex::new(r#"(?i)(/(?:sig|lsig|ip)/)([^/\s?"'&]+)"#)
                    .expect("path secret segment regex"),
                "${1}[REDACTED]",
            ),
            (
                Regex::new(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}").expect("email regex"),
                "[REDACTED_EMAIL]",
            ),
            (
                Regex::new(r"(?i)\b(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}\b").expect("ipv6 full regex"),
                "[REDACTED_IP]",
            ),
            (
                Regex::new(
                    r"(?i)\b(?:(?:[0-9a-f]{1,4}:){1,5}:(?:[0-9a-f]{1,4}:){0,4}|(?:[0-9a-f]{1,4}:){6})(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\b",
                )
                .expect("ipv6 mixed ipv4 regex"),
                "[REDACTED_IP]",
            ),
            (
                Regex::new(
                    r"(?i)\b(?:[0-9a-f]{1,4}:){1,7}:(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,6})\b",
                )
                .expect("ipv6 compressed regex"),
                "[REDACTED_IP]",
            ),
            (
                Regex::new(
                    r"(?i)(^|[^A-Za-z0-9_])(::(?:(?:ffff:)?(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)|(?:ffff:)?[0-9a-f]{1,4}(?::[0-9a-f]{1,4})*))\b",
                )
                .expect("ipv6 leading compressed regex"),
                "${1}[REDACTED_IP]",
            ),
            (
                Regex::new(r"(?i)\b((?:[0-9a-f]{1,4}:){0,6}[0-9a-f]{1,4}::)($|[^A-Za-z0-9_:])")
                    .expect("ipv6 trailing compressed regex"),
                "[REDACTED_IP]${2}",
            ),
            (
                Regex::new(
                    r"\b(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\b",
                )
                .expect("ipv4 regex"),
                "[REDACTED_IP]",
            ),
        ]
    })
}

pub fn redact_sensitive_data(input: &str) -> String {
    let mut output = input.to_string();
    for (regex, replacement) in redaction_rules() {
        if let std::borrow::Cow::Owned(replaced) = regex.replace_all(&output, *replacement) {
            output = replaced;
        }
    }
    output
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

impl DiagnosticsBuffer {
    pub fn new(capacity: usize) -> Self {
        Self {
            capacity,
            entries: Mutex::new(VecDeque::with_capacity(capacity)),
        }
    }

    pub fn log(&self, category: &str, message: &str) {
        if self.capacity == 0 {
            return;
        }
        let entry = DiagnosticEntry {
            timestamp_unix_ms: now_unix_ms(),
            category: redact_sensitive_data(category),
            message: redact_sensitive_data(message),
        };
        let mut guard = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        if guard.len() >= self.capacity {
            guard.pop_front();
        }
        guard.push_back(entry);
    }

    pub fn entries(&self) -> Vec<DiagnosticEntry> {
        let guard = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        guard.iter().cloned().collect()
    }

    pub fn export_text(&self) -> String {
        let guard = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        guard
            .iter()
            .map(|e| format!("{} [{}] {}", e.timestamp_unix_ms, e.category, e.message))
            .collect::<Vec<_>>()
            .join("\n")
    }

    pub fn clear(&self) {
        let mut guard = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        guard.clear();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_redact_all_secret_and_pii_classes() {
        let sample = concat!(
            "jwt=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjMifQ.signature123 ",
            "Authorization: SAPISIDHASH 1700000000_abcdef0123456789 ",
            "Authorization: SAPISIDHASH 1700_abc SAPISID1PHASH 1700_def SAPISID3PHASH 1700_ghi ",
            "Authorization: Bearer tok_123 ",
            "Cookie: SAPISID=abc/def; HSID=999\n",
            "bare SAPISID=rawsecret/123 and __Secure-3PAPISID=raw3p/456 ",
            "sig=abcd&token=efgh&api_key=ijkl ",
            "user@example.com ",
            "192.168.1.42 ",
            "2001:db8::1 ",
            "2001:0db8:85a3:0000:0000:8a2e:0370:7334 ",
            "2001:db8:: ",
            "fe80:: ",
            "2001:: ",
            "::1"
        );
        let redacted = redact_sensitive_data(sample);
        for forbidden in [
            "eyJhbGciOiJIUzI1NiJ9",
            "signature123",
            "1700000000_abcdef0123456789",
            "1700_abc",
            "1700_def",
            "1700_ghi",
            "tok_123",
            "abc/def",
            "HSID=999",
            "rawsecret/123",
            "raw3p/456",
            "abcd",
            "efgh",
            "ijkl",
            "user@example.com",
            "192.168.1.42",
            "2001:db8::1",
            "2001:0db8:85a3:0000:0000:8a2e:0370:7334",
            "2001:db8::",
            "fe80::",
            "2001::",
            "::1",
        ] {
            assert!(
                !redacted.contains(forbidden),
                "expected `{forbidden}` to be redacted in: {redacted}"
            );
        }
        assert!(redacted.contains("SAPISIDHASH [REDACTED]"));
        assert!(redacted.contains("SAPISID1PHASH [REDACTED]"));
        assert!(redacted.contains("SAPISID3PHASH [REDACTED]"));
    }

    #[test]
    fn test_redact_json_colon_separated_secret_fields() {
        let sample = concat!(
            r#"{"access_token":"tok_json_1","refresh_token":"rtok_json_2","id_token":"itok_json_3","#,
            r#""api_key":"akey_json_4","cookie":"SID=json_cookie","sapisid":"json_sap","#,
            r#""__Secure-3PAPISID":"json_3p","password":"pw_json_5","secret":"sec_json_6","#,
            r#""token":"t_json_7","sig":"sig_json_8","signature":"signature_json_9","ok":"keep_me"}"#
        );
        let redacted = redact_sensitive_data(sample);
        for forbidden in [
            "tok_json_1",
            "rtok_json_2",
            "itok_json_3",
            "akey_json_4",
            "SID=json_cookie",
            "json_cookie",
            "json_sap",
            "json_3p",
            "pw_json_5",
            "sec_json_6",
            "t_json_7",
            "sig_json_8",
            "signature_json_9",
        ] {
            assert!(
                !redacted.contains(forbidden),
                "expected `{forbidden}` to be redacted in: {redacted}"
            );
        }
        assert!(redacted.contains(r#""ok":"keep_me""#));
    }

    #[test]
    fn test_ring_buffer_drops_oldest_and_redacts_before_storage() {
        let buf = DiagnosticsBuffer::new(3);
        buf.log("cat", "entry 1 SAPISID=secret_one");
        buf.log("cat", "entry 2 user@example.com");
        buf.log("cat", "entry 3 192.168.1.10");
        buf.log("cat", "entry 4 Bearer tok_four");

        let entries = buf.entries();
        assert_eq!(entries.len(), 3);
        assert!(entries[0].message.contains("entry 2"));
        assert!(entries[1].message.contains("entry 3"));
        assert!(entries[2].message.contains("entry 4"));
        assert!(!entries[0].message.contains("user@example.com"));
        assert!(!entries[1].message.contains("192.168.1.10"));
        assert!(!entries[2].message.contains("tok_four"));

        let exported = buf.export_text();
        assert!(exported.contains("entry 2"));
        assert!(!exported.contains("entry 1"));

        buf.clear();
        assert!(buf.entries().is_empty());
    }

    #[test]
    fn test_redact_googlevideo_params_basic_auth_rotation_cookies_json_and_mixed_ipv6() {
        let sample = concat!(
            "https://rr1.googlevideo.com/videoplayback?itag=140&lsig=AG3C_secret_lsig&ip=2001%3A0db8%3A%3A1&sig=AOq0_secret_sig ",
            "https://rr1.googlevideo.com/videoplayback/expire/1700000100/ip/2001%3Adb8%3A%3A2/lsig/path_lsig_val/sig/path_sig_val/itag/140 ",
            "Authorization: Basic dXNlcjpwYXNz ",
            r#"{"authorization":"Custom tok_auth_json","x-api-key":"xkey_json","set-cookie":"SID=sc_json","ok":"keep"} "#,
            "SIDCC=rot_sidcc __Secure-1PSIDTS=rot_1ts __Secure-3PSIDTS=rot_3ts __Secure-1PSIDCC=rot_1cc __Secure-3PSIDCC=rot_3cc ",
            "2001:db8::192.168.1.1 ::192.168.1.1 cafe:192.0.2.5"
        );
        let redacted = redact_sensitive_data(sample);
        for forbidden in [
            "AG3C_secret_lsig",
            "2001%3A0db8",
            "AOq0_secret_sig",
            "2001%3Adb8",
            "path_lsig_val",
            "path_sig_val",
            "dXNlcjpwYXNz",
            "tok_auth_json",
            "xkey_json",
            "sc_json",
            "rot_sidcc",
            "rot_1ts",
            "rot_3ts",
            "rot_1cc",
            "rot_3cc",
            "192.168.1.1",
            ".168.1.1",
            "192.0.2.5",
        ] {
            assert!(
                !redacted.contains(forbidden),
                "expected `{forbidden}` to be redacted in: {redacted}"
            );
        }
        assert!(redacted.contains("itag=140"));
        assert!(redacted.contains(r#""ok":"keep""#));
        assert!(redacted.contains("Basic [REDACTED]"));
        assert!(redacted.contains("cafe:[REDACTED_IP]"));
    }
}
