use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::task::JoinHandle;

const MAX_HEADER_BYTES: usize = 64 * 1024;

#[derive(Debug, Clone)]
pub struct RecordedRequest {
    pub method: String,
    pub target: String,
    pub headers: HashMap<String, String>,
    pub body: Vec<u8>,
}

#[derive(Debug, Clone)]
pub struct MockResponse {
    pub status: u16,
    pub content_type: String,
    pub headers: Vec<(String, String)>,
    pub body: String,
}

impl MockResponse {
    pub fn json(status: u16, body: impl Into<String>) -> Self {
        Self {
            status,
            content_type: "application/json".to_string(),
            headers: Vec::new(),
            body: body.into(),
        }
    }

    pub fn text(status: u16, body: impl Into<String>) -> Self {
        Self {
            status,
            content_type: "text/plain; charset=utf-8".to_string(),
            headers: Vec::new(),
            body: body.into(),
        }
    }

    pub fn redirect(location: impl Into<String>) -> Self {
        Self {
            status: 302,
            content_type: "text/plain; charset=utf-8".to_string(),
            headers: vec![("Location".to_string(), location.into())],
            body: String::new(),
        }
    }
}

pub struct TestHttpServer {
    base_url: String,
    requests: Arc<Mutex<Vec<RecordedRequest>>>,
    accept_task: JoinHandle<()>,
}

impl TestHttpServer {
    pub async fn start<F>(handler: F) -> Self
    where
        F: Fn(RecordedRequest) -> MockResponse + Send + Sync + 'static,
    {
        let listener = TcpListener::bind("127.0.0.1:0")
            .await
            .expect("bind local test server");
        let addr = listener.local_addr().expect("local test server addr");
        let base_url = format!("http://{addr}");
        let requests = Arc::new(Mutex::new(Vec::new()));
        let requests_for_accept = Arc::clone(&requests);
        let handler = Arc::new(handler);

        let accept_task = tokio::spawn(async move {
            while let Ok((stream, _)) = listener.accept().await {
                let req_store = Arc::clone(&requests_for_accept);
                let handler_clone = Arc::clone(&handler);
                tokio::spawn(async move {
                    handle_connection(stream, req_store, handler_clone).await;
                });
            }
        });

        Self {
            base_url,
            requests,
            accept_task,
        }
    }

    pub fn base_url(&self) -> String {
        self.base_url.clone()
    }

    pub fn requests(&self) -> Vec<RecordedRequest> {
        let guard = self.requests.lock().unwrap_or_else(|e| e.into_inner());
        guard.clone()
    }
}

impl Drop for TestHttpServer {
    fn drop(&mut self) {
        self.accept_task.abort();
    }
}

async fn handle_connection<F>(
    mut stream: TcpStream,
    requests: Arc<Mutex<Vec<RecordedRequest>>>,
    handler: Arc<F>,
) where
    F: Fn(RecordedRequest) -> MockResponse + Send + Sync + 'static,
{
    let Some(recorded) = read_http_request(&mut stream).await else {
        return;
    };

    {
        let mut guard = requests.lock().unwrap_or_else(|e| e.into_inner());
        guard.push(recorded.clone());
    }

    let handler_for_blocking = Arc::clone(&handler);
    let response = tokio::task::spawn_blocking(move || handler_for_blocking(recorded))
        .await
        .expect("mock handler panicked");
    let reason = reason_phrase(response.status);
    let body_bytes = response.body.as_bytes();
    let mut head = format!(
        "HTTP/1.1 {} {}\r\nContent-Type: {}\r\nContent-Length: {}\r\nConnection: close\r\n",
        response.status,
        reason,
        response.content_type,
        body_bytes.len()
    );
    for (name, value) in &response.headers {
        head.push_str(&format!("{name}: {value}\r\n"));
    }
    head.push_str("\r\n");

    let _ = stream.write_all(head.as_bytes()).await;
    let _ = stream.write_all(body_bytes).await;
    let _ = stream.flush().await;
}

async fn read_http_request(stream: &mut TcpStream) -> Option<RecordedRequest> {
    let mut buf = Vec::with_capacity(4096);
    let mut chunk = [0u8; 4096];

    let header_end = loop {
        if let Some(pos) = find_header_end(&buf) {
            break pos;
        }
        if buf.len() >= MAX_HEADER_BYTES {
            return None;
        }
        let n = stream.read(&mut chunk).await.ok()?;
        if n == 0 {
            return None;
        }
        buf.extend_from_slice(&chunk[..n]);
    };

    let header_bytes = &buf[..header_end];
    let header_text = String::from_utf8_lossy(header_bytes);
    let mut lines = header_text.split("\r\n");
    let request_line = lines.next()?;
    let mut parts = request_line.split_whitespace();
    let method = parts.next()?.to_string();
    let target = parts.next()?.to_string();

    let mut headers = HashMap::new();
    for line in lines {
        if let Some((name, value)) = line.split_once(':') {
            headers.insert(name.trim().to_ascii_lowercase(), value.trim().to_string());
        }
    }

    let content_length = headers
        .get("content-length")
        .and_then(|v| v.parse::<usize>().ok())
        .unwrap_or(0);

    let body_start = header_end + 4;
    let mut body = buf[body_start..].to_vec();
    while body.len() < content_length {
        let n = stream.read(&mut chunk).await.ok()?;
        if n == 0 {
            break;
        }
        body.extend_from_slice(&chunk[..n]);
    }
    body.truncate(content_length);

    Some(RecordedRequest {
        method,
        target,
        headers,
        body,
    })
}

fn find_header_end(buf: &[u8]) -> Option<usize> {
    buf.windows(4).position(|w| w == b"\r\n\r\n")
}

fn reason_phrase(status: u16) -> &'static str {
    match status {
        200 => "OK",
        201 => "Created",
        204 => "No Content",
        301 => "Moved Permanently",
        302 => "Found",
        307 => "Temporary Redirect",
        308 => "Permanent Redirect",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        429 => "Too Many Requests",
        500 => "Internal Server Error",
        502 => "Bad Gateway",
        503 => "Service Unavailable",
        _ => "Status",
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Condvar;
    use std::time::Duration;

    #[tokio::test(flavor = "multi_thread", worker_threads = 4)]
    async fn test_mock_server_serves_concurrent_connections() {
        let state = Arc::new((Mutex::new(0usize), Condvar::new()));
        let server = TestHttpServer::start(move |req| {
            let (lock, cvar) = &*state;
            let mut count = lock.lock().unwrap_or_else(|e| e.into_inner());
            *count += 1;
            cvar.notify_all();
            let (count, _) = cvar
                .wait_timeout_while(count, Duration::from_secs(2), |c| *c < 2)
                .unwrap_or_else(|e| e.into_inner());
            if *count >= 2 {
                MockResponse::text(200, req.target)
            } else {
                MockResponse::text(500, "timed out waiting for concurrent request")
            }
        })
        .await;

        let client = reqwest::Client::new();
        let url_a = format!("{}/a", server.base_url());
        let url_b = format!("{}/b", server.base_url());

        let result = tokio::time::timeout(Duration::from_secs(2), async {
            tokio::join!(client.get(&url_a).send(), client.get(&url_b).send())
        })
        .await
        .expect("concurrent requests must not deadlock");

        let resp_a = result.0.expect("request a ok");
        let resp_b = result.1.expect("request b ok");
        assert_eq!(resp_a.status(), 200);
        assert_eq!(resp_b.status(), 200);
        assert_eq!(resp_a.text().await.unwrap(), "/a");
        assert_eq!(resp_b.text().await.unwrap(), "/b");
        assert_eq!(server.requests().len(), 2);
    }

    #[tokio::test]
    async fn test_mock_server_json_redirect_and_body_recording() {
        let server = TestHttpServer::start(|req| match req.target.as_str() {
            "/redir" => MockResponse::redirect("/target"),
            "/echo" => MockResponse::json(200, String::from_utf8_lossy(&req.body).into_owned()),
            _ => MockResponse::text(404, "missing"),
        })
        .await;

        let client = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .unwrap();

        let redir = client
            .get(format!("{}/redir", server.base_url()))
            .send()
            .await
            .unwrap();
        assert_eq!(redir.status(), 302);
        assert_eq!(
            redir.headers().get("location").unwrap().to_str().unwrap(),
            "/target"
        );

        let echo = client
            .post(format!("{}/echo", server.base_url()))
            .header("X-Custom-Header", "stave")
            .body(r#"{"ok":true}"#)
            .send()
            .await
            .unwrap();
        assert_eq!(echo.status(), 200);
        assert_eq!(
            echo.headers()
                .get("content-type")
                .unwrap()
                .to_str()
                .unwrap(),
            "application/json"
        );
        assert_eq!(echo.text().await.unwrap(), r#"{"ok":true}"#);

        let recorded = server.requests();
        assert_eq!(recorded.len(), 2);
        assert_eq!(recorded[1].method, "POST");
        assert_eq!(recorded[1].headers.get("x-custom-header").unwrap(), "stave");
        assert_eq!(recorded[1].body, br#"{"ok":true}"#);
    }
}
