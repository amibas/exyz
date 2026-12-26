use crate::{AsyncClient, AsyncRateLimiter, Auth, ClientConfig, AsyncError, UploadDraft};
use std::future::Future;
use std::pin::Pin;
use std::sync::Arc;
use std::time::{Duration, SystemTime};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpListener;
use tokio::sync::{mpsc, Semaphore};
use tokio::time::timeout;

const AUTH: Auth<'_> = Auth {
    username: "reader",
    api_key: "example-key",
};
const DEADLINE: Duration = Duration::from_secs(5);

struct Stub(TcpListener);

impl Stub {
    async fn bind() -> Self {
        Self(TcpListener::bind("127.0.0.1:0").await.unwrap())
    }

    fn origin(&self) -> String {
        format!("http://{}", self.0.local_addr().unwrap())
    }

    async fn respond(&self, status: u16, headers: &[(&str, &str)], body: &str) -> String {
        timeout(DEADLINE, async {
            let (socket, _) = self.0.accept().await.unwrap();
            let mut socket = BufReader::new(socket);
            let mut request = String::new();
            let mut length = 0;
            loop {
                let offset = request.len();
                assert_ne!(socket.read_line(&mut request).await.unwrap(), 0);
                let line = &request[offset..];
                if line == "\r\n" {
                    break;
                }
                if let Some((name, value)) = line.split_once(':') {
                    if name.eq_ignore_ascii_case("content-length") {
                        length = value.trim().parse().unwrap();
                    }
                }
            }
            let mut payload = vec![0; length];
            socket.read_exact(&mut payload).await.unwrap();
            request.push_str(std::str::from_utf8(&payload).unwrap());

            let mut response = format!(
                "HTTP/1.1 {status} Stub\r\nContent-Length: {}\r\nConnection: close\r\n",
                body.len()
            );
            for (name, value) in headers {
                response.push_str(&format!("{name}: {value}\r\n"));
            }
            response.push_str("\r\n");
            response.push_str(body);
            socket
                .get_mut()
                .write_all(response.as_bytes())
                .await
                .unwrap();
            request
        })
        .await
        .expect("expected HTTP request")
    }
}

struct Gate {
    events: mpsc::UnboundedSender<LimiterEvent>,
    permits: Semaphore,
}

#[derive(Debug, PartialEq, Eq)]
enum LimiterEvent {
    Acquire(String),
    RetryAfter(String, Duration),
}

impl AsyncRateLimiter for Gate {
    fn acquire<'a>(&'a self, origin: &'a str) -> Pin<Box<dyn Future<Output = ()> + Send + 'a>> {
        Box::pin(async move {
            self.events
                .send(LimiterEvent::Acquire(origin.to_owned()))
                .unwrap();
            self.permits.acquire().await.unwrap().forget();
        })
    }

    fn on_retry_after(&self, origin: &str, delay: Duration) {
        self.events
            .send(LimiterEvent::RetryAfter(origin.to_owned(), delay))
            .unwrap();
    }
}

#[tokio::test]
async fn settings_paces_every_hop_and_reports_cooldown_to_the_limiter() {
    let stub = Stub::bind().await;
    let origin = stub.origin();
    let (tx, mut events) = mpsc::unbounded_channel();
    let gate = Arc::new(Gate {
        events: tx,
        permits: Semaphore::new(0),
    });
    let mut config = ClientConfig::new(format!("{origin}/api///"));
    config.limiter = Some(gate.clone());
    let client = AsyncClient::with_config("blep-api test", config).unwrap();
    let update = tokio::spawn(async move {
        client
            .update_settings(42, &serde_json::json!({ "profile_about": "hello" }), AUTH)
            .await
    });

    for (method_path, status, headers) in [
        ("PATCH /api/users/42.json ", 204, &[][..]),
        ("GET /api/users/me.json ", 503, &[("Retry-After", "23")][..]),
    ] {
        assert_eq!(
            timeout(DEADLINE, events.recv()).await.unwrap(),
            Some(LimiterEvent::Acquire(origin.clone()))
        );
        assert!(timeout(Duration::ZERO, stub.0.accept()).await.is_err());
        gate.permits.add_permits(1);
        let request = stub.respond(status, headers, "").await;
        assert!(request.starts_with(method_path), "{request}");
    }
    let error = timeout(DEADLINE, update)
        .await
        .unwrap()
        .unwrap()
        .unwrap_err();
    assert_eq!(error.retry_after(), Some(Duration::from_secs(23)));
    assert_eq!(
        events.try_recv().unwrap(),
        LimiterEvent::RetryAfter(origin, Duration::from_secs(23))
    );
}

#[tokio::test]
async fn cancelling_settings_while_waiting_skips_the_refetch() {
    let stub = Stub::bind().await;
    let origin = stub.origin();
    let (tx, mut events) = mpsc::unbounded_channel();
    let gate = Arc::new(Gate {
        events: tx,
        permits: Semaphore::new(1),
    });
    let client = AsyncClient::with_base_url("blep-api test", &origin)
        .unwrap()
        .with_rate_limiter(gate.clone());
    let update = tokio::spawn({
        let client = client.clone();
        async move {
            client
                .update_settings(42, &serde_json::json!({ "profile_about": "hello" }), AUTH)
                .await
        }
    });

    let patch = stub.respond(204, &[], "").await;
    assert!(patch.starts_with("PATCH /users/42.json "));
    for _ in 0..2 {
        assert_eq!(
            timeout(DEADLINE, events.recv()).await.unwrap(),
            Some(LimiterEvent::Acquire(origin.clone()))
        );
    }
    update.abort();
    assert!(update.await.unwrap_err().is_cancelled());
    assert!(timeout(Duration::ZERO, stub.0.accept()).await.is_err());

    gate.permits.add_permits(1);
    let (get, result) = tokio::join!(
        stub.respond(200, &[], r#"{"id":42,"name":"reader"}"#),
        timeout(DEADLINE, client.settings(AUTH)),
    );
    assert!(get.starts_with("GET /users/me.json "));
    assert_eq!(result.unwrap().unwrap().id, 42);
}

#[tokio::test]
async fn authenticated_redirect_returns_its_status_without_contacting_the_target() {
    let stub = Stub::bind().await;
    let target = Stub::bind().await;
    let location = format!("{}/target", target.origin());
    let headers = [("Location", location.as_str())];
    let client = AsyncClient::with_base_url("blep-api test", &stub.origin()).unwrap();
    let (request, result) = tokio::join!(
        stub.respond(302, &headers, ""),
        timeout(DEADLINE, client.verify(AUTH)),
    );
    assert!(request.contains("\r\nauthorization: Basic "));
    assert!(matches!(result.unwrap(), Err(AsyncError::Status(302))));
    assert!(timeout(Duration::ZERO, target.0.accept()).await.is_err());
}

#[cfg(feature = "blocking")]
#[tokio::test]
async fn blocking_rate_limit_remains_a_legacy_status_error() {
    let stub = Stub::bind().await;
    let origin = stub.origin();
    let verify = tokio::task::spawn_blocking(move || {
        crate::Client::with_base_url("blep-api test", &origin)
            .unwrap()
            .verify(AUTH)
    });
    let request = stub.respond(429, &[("Retry-After", "30")], "").await;
    assert!(request.starts_with("GET /users/me.json "));
    let result = timeout(DEADLINE, verify).await.unwrap().unwrap();
    assert!(matches!(result, Err(crate::Error::Status(429))));
}

#[cfg(feature = "blocking")]
#[tokio::test]
async fn blocking_client_can_verify_an_account_through_the_async_transport() {
    let stub = Stub::bind().await;
    let origin = stub.origin();
    let verify = tokio::task::spawn_blocking(move || {
        crate::Client::with_base_url("blep-api test", &origin)
            .unwrap()
            .verify(AUTH)
    });
    let request = stub.respond(200, &[], r#"{"id":42,"name":"reader"}"#).await;
    assert!(request.starts_with("GET /users/me.json "));
    assert_eq!(
        timeout(DEADLINE, verify)
            .await
            .unwrap()
            .unwrap()
            .unwrap()
            .id,
        42
    );
}

#[tokio::test]
async fn retry_after_keeps_http_status_and_rfc_delay() {
    let stub = Stub::bind().await;
    let future_date = httpdate::fmt_http_date(SystemTime::now() + Duration::from_secs(600));
    for (status, header, expected) in [
        (429, "17", Some(17..=17)),
        (503, future_date.as_str(), Some(590..=600)),
        (429, "Sun, 06 Nov 1994 08:49:37 GMT", Some(0..=0)),
        (503, "0", Some(0..=0)),
        (503, "+2", None),
        (403, "17", None),
    ] {
        let client = AsyncClient::with_base_url("blep-api test", &stub.origin()).unwrap();
        let headers = [("Retry-After", header)];
        let (request, result) = tokio::join!(
            stub.respond(status, &headers, ""),
            timeout(DEADLINE, client.verify(AUTH)),
        );
        assert!(request.starts_with("GET /users/me.json HTTP/1.1\r\n"));
        let error = result.unwrap().unwrap_err();
        assert_eq!(error.status(), Some(status));
        assert_eq!(error.to_string(), format!("Blep returned HTTP {status}"));
        match expected {
            Some(range) => assert!(range.contains(&error.retry_after().unwrap().as_secs())),
            None => {
                assert_eq!(error.retry_after(), None);
                assert!(matches!(error, AsyncError::Status(code) if code == status));
            }
        }
    }
}

#[tokio::test]
async fn streamed_upload_preserves_retry_after() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_base_url("blep-api test", &stub.origin()).unwrap();
    let draft = UploadDraft {
        tags: "test_tag".to_owned(),
        source: String::new(),
        rating: "s".to_owned(),
        description: None,
        parent_id: None,
        referer_url: None,
        md5_confirmation: None,
        as_pending: None,
    };
    let path = std::path::Path::new(concat!(env!("CARGO_MANIFEST_DIR"), "/Cargo.toml"));
    let (request, result) = tokio::join!(
        stub.respond(503, &[("Retry-After", "7")], ""),
        timeout(DEADLINE, client.upload_file(&draft, path, AUTH)),
    );
    assert!(request.starts_with("POST /uploads.json HTTP/1.1\r\n"));
    assert!(request.contains("name=\"upload[file]\"; filename=\"Cargo.toml\""));
    assert!(request.contains("[package]\n") || request.contains("[package]\r\n"));
    let error = result.unwrap().unwrap_err();
    assert_eq!(error.status(), Some(503));
    assert_eq!(error.retry_after(), Some(Duration::from_secs(7)));
}
