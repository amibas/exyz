use std::future::Future;
use std::path::Path;
use std::pin::Pin;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpListener;
use tokio::sync::Notify;
use tokio::task::JoinHandle;

use crate::{
    AsyncClient, AsyncError, AsyncRateLimiter, ClientConfig, Error, PopularScale, UploadDraft,
};

const USER_AGENT: &str = "e621-api-tests/1.0 (loopback)";

#[derive(Debug, PartialEq, Eq)]
enum LimiterEvent {
    Acquire(String),
    RetryAfter(String, Duration),
}

#[derive(Default)]
struct RecordingLimiter(Mutex<Vec<LimiterEvent>>);

impl AsyncRateLimiter for RecordingLimiter {
    fn acquire<'a>(&'a self, origin: &'a str) -> Pin<Box<dyn Future<Output = ()> + Send + 'a>> {
        Box::pin(async move {
            self.0
                .lock()
                .unwrap()
                .push(LimiterEvent::Acquire(origin.into()));
        })
    }

    fn on_retry_after(&self, origin: &str, delay: Duration) {
        self.0
            .lock()
            .unwrap()
            .push(LimiterEvent::RetryAfter(origin.into(), delay));
    }
}

async fn serve(
    replies: Vec<(impl AsRef<str> + Send + 'static, &'static str)>,
) -> (String, JoinHandle<Vec<String>>) {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let origin = format!("http://{}", listener.local_addr().unwrap());
    let task = tokio::spawn(async move {
        let mut requests = Vec::new();
        for (status, body) in replies {
            let (stream, _) = listener.accept().await.unwrap();
            let mut stream = BufReader::new(stream);
            let mut headers = String::new();
            loop {
                let start = headers.len();
                assert_ne!(stream.read_line(&mut headers).await.unwrap(), 0);
                if &headers[start..] == "\r\n" {
                    break;
                }
            }
            let length: usize = headers
                .lines()
                .filter_map(|line| line.split_once(':'))
                .find(|(name, _)| name.eq_ignore_ascii_case("content-length"))
                .map_or(0, |(_, value)| value.trim().parse().unwrap());
            let mut body_bytes = vec![0; length];
            stream.read_exact(&mut body_bytes).await.unwrap();
            headers.push_str(&String::from_utf8(body_bytes).unwrap());
            requests.push(headers);
            let response = format!(
                "HTTP/1.1 {}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                status.as_ref(),
                body.len()
            );
            stream.write_all(response.as_bytes()).await.unwrap();
        }
        requests
    });
    (origin, task)
}

#[tokio::test]
async fn async_search_uses_the_configured_site() {
    let (origin, server) = serve(vec![("200 OK", r#"{"posts":[{"id":42}]}"#)]).await;
    let client = AsyncClient::with_base_url(USER_AGENT, &format!("{origin}/mirror///")).unwrap();

    let posts = client.search("rating:s", 2, 5, None).await.unwrap();

    assert_eq!(posts[0].id, 42);
    assert!(server.await.unwrap()[0].starts_with(
        "GET /mirror/posts.json?tags=rating%3As&limit=5&mode=extended&v2=true&page=2 HTTP/1.1\r\n"
    ));
}

#[tokio::test]
async fn retry_after_is_preserved_on_requests_and_uploads_without_retrying() {
    let (origin, server) = serve(vec![
        ("429 Too Many Requests\r\nRetry-After: 17", ""),
        (
            "503 Service Unavailable\r\nRetry-After: Sun, 06 Nov 1994 08:49:37 GMT",
            "",
        ),
        ("429 Too Many Requests\r\nRetry-After: 0", ""),
        ("429 Too Many Requests\r\nRetry-After: +10", ""),
        ("404 Not Found\r\nRetry-After: 20", ""),
    ])
    .await;
    let limiter = Arc::new(RecordingLimiter::default());
    let client = AsyncClient::with_config(
        USER_AGENT,
        ClientConfig {
            limiter: Some(limiter.clone()),
            ..ClientConfig::new(&origin)
        },
    )
    .unwrap();
    let error = client.post(42, None).await.unwrap_err();
    assert_eq!(error.status(), Some(429));
    assert_eq!(error.retry_after(), Some(Duration::from_secs(17)));
    assert_eq!(error.to_string(), "server returned HTTP status 429");

    let error = client
        .upload_from_url(
            &upload_draft(),
            "https://media.example/file.jpg",
            ("user", "key"),
        )
        .await
        .unwrap_err();
    assert_eq!(error.status(), Some(503));
    assert_eq!(error.retry_after(), Some(Duration::ZERO));

    let error = client.post(43, None).await.unwrap_err();
    assert_eq!(error.retry_after(), Some(Duration::ZERO));
    let error = client.post(44, None).await.unwrap_err();
    assert_eq!(error.status(), Some(429));
    assert_eq!(error.retry_after(), None);
    let error = client.post(45, None).await.unwrap_err();
    assert_eq!(error.status(), Some(404));
    assert_eq!(error.retry_after(), None);

    let requests = server.await.unwrap();
    assert!(requests[0].starts_with("GET /posts/42.json?"));
    assert!(requests[1].starts_with("POST /uploads.json "));
    assert!(requests[2].starts_with("GET /posts/43.json?"));
    assert_eq!(
        *limiter.0.lock().unwrap(),
        [
            LimiterEvent::Acquire(origin.clone()),
            LimiterEvent::RetryAfter(origin.clone(), Duration::from_secs(17)),
            LimiterEvent::Acquire(origin.clone()),
            LimiterEvent::RetryAfter(origin.clone(), Duration::ZERO),
            LimiterEvent::Acquire(origin.clone()),
            LimiterEvent::RetryAfter(origin.clone(), Duration::ZERO),
            LimiterEvent::Acquire(origin.clone()),
            LimiterEvent::Acquire(origin),
        ]
    );
}

fn upload_draft() -> UploadDraft {
    UploadDraft {
        tags: "example".into(),
        source: String::new(),
        rating: "s".into(),
        description: None,
        parent_id: None,
        referer_url: None,
        md5_confirmation: None,
        as_pending: None,
        locked_rating: None,
        locked_tags: None,
    }
}

#[tokio::test]
async fn file_upload_sends_multipart_form_with_filename_and_contents() {
    let (origin, server) = serve(vec![("200 OK", r#"{"success":true,"post_id":42}"#)]).await;
    let client = AsyncClient::with_base_url(USER_AGENT, &origin).unwrap();
    let file = Path::new(env!("CARGO_MANIFEST_DIR")).join("Cargo.toml");

    let result = client
        .upload_file(&upload_draft(), &file, ("user", "key"))
        .await
        .unwrap();

    assert_eq!(result.post_id, Some(42));
    let requests = server.await.unwrap();
    assert!(requests[0].starts_with("POST /uploads.json "));
    assert!(requests[0].contains("content-type: multipart/form-data; boundary="));
    assert!(requests[0].contains("name=\"upload[file]\"; filename=\"Cargo.toml\""));
    assert!(requests[0].contains(include_str!("../Cargo.toml")));
}

#[cfg(feature = "blocking")]
#[tokio::test]
async fn synchronous_client_uses_the_same_configured_endpoint() {
    let (origin, server) = serve(vec![("200 OK", r#"{"id":42}"#)]).await;
    let client = crate::Client::with_base_url(USER_AGENT, &origin).unwrap();

    let post = tokio::task::spawn_blocking(move || client.post(42, None))
        .await
        .unwrap()
        .unwrap();

    assert_eq!(post.id, 42);
    assert!(server.await.unwrap()[0].starts_with("GET /posts/42.json?mode=extended&v2=true "));
}

#[cfg(feature = "blocking")]
#[tokio::test]
async fn synchronous_rate_limit_remains_a_legacy_status_error() {
    let (origin, server) = serve(vec![("429 Too Many Requests\r\nRetry-After: 30", "")]).await;
    let client = crate::Client::with_base_url(USER_AGENT, &origin).unwrap();
    let result = tokio::task::spawn_blocking(move || client.post(1, None))
        .await
        .unwrap();
    assert!(matches!(result, Err(Error::Status { status: 429 })));
    assert!(server.await.unwrap()[0].starts_with("GET /posts/1.json?mode=extended&v2=true "));
}

#[tokio::test]
async fn retry_after_http_date_preserves_a_future_delay() {
    let deadline = SystemTime::UNIX_EPOCH
        + Duration::from_secs(
            (SystemTime::now() + Duration::from_secs(60))
                .duration_since(SystemTime::UNIX_EPOCH)
                .unwrap()
                .as_secs(),
        );
    let header = format!(
        "503 Service Unavailable\r\nRetry-After: {}",
        httpdate::fmt_http_date(deadline)
    );
    let (origin, server) = serve(vec![(header, "")]).await;
    let client = AsyncClient::with_base_url(USER_AGENT, &origin).unwrap();

    let before = SystemTime::now();
    let error = client.post(1, None).await.unwrap_err();
    let after = SystemTime::now();

    assert_eq!(error.status(), Some(503));
    let expected =
        deadline.duration_since(after).unwrap()..=deadline.duration_since(before).unwrap();
    assert!(expected.contains(&error.retry_after().unwrap()));
    server.await.unwrap();
}

#[test]
fn rejects_unsafe_base_urls_and_explicit_destinations() {
    for value in [
        "http://example.com",
        "http://localhost:8080",
        "http://127.0.0.2",
        "http://127.1",
        "https:///example.com",
        "https://",
        concat!("https://user", ":example", "@example.com"),
        "https://@example.com",
        "https://example.com/?",
        "https://example.com/#fragment",
        " https://example.com",
    ] {
        assert!(
            matches!(
                AsyncClient::with_base_url(USER_AGENT, value),
                Err(AsyncError::InvalidBaseUrl)
            ),
            "{value}"
        );
    }
    for config in [
        ClientConfig {
            safe_origin: Some("https://example.com?other".into()),
            ..Default::default()
        },
        ClientConfig {
            static_media_base: Some("http://example.com/media".into()),
            ..Default::default()
        },
    ] {
        assert!(matches!(
            AsyncClient::with_config(USER_AGENT, config),
            Err(AsyncError::InvalidBaseUrl)
        ));
    }
}

#[tokio::test]
async fn custom_sites_filter_safe_popular_without_fabricating_media_urls() {
    let (origin, server) = serve(vec![(
        "200 OK",
        r#"{"posts":[
        {"id":42,"rating":"s","files":{"meta":{"ext":"webm","md5":"abcdef","has_sample":true}}},
        {"id":43,"rating":"e"}
    ]}"#,
    )])
    .await;
    let client = AsyncClient::with_config(
        USER_AGENT,
        ClientConfig {
            base_url: origin,
            ..Default::default()
        },
    )
    .unwrap();

    let posts = client
        .popular(
            "2026-11-02",
            PopularScale::Week,
            true,
            Some(("user", "key")),
        )
        .await
        .unwrap();

    assert_eq!(posts.len(), 1);
    let post = &posts[0];
    assert_eq!(post.id, 42);
    assert!(post.original.is_empty());
    assert!(post.preview.is_empty());
    assert!(post.sample.is_empty());
    assert!(post.video.is_empty());
    assert!(post.video_sources.is_empty());
    let requests = server.await.unwrap();
    assert!(requests[0]
        .starts_with("GET /popular.json?date=2026-11-02&mode=extended&v2=true&scale=week "));
    assert!(requests[0].contains("\r\nauthorization: Basic dXNlcjprZXk=\r\n"));
}

#[tokio::test]
async fn safe_origin_receives_no_credentials_and_can_use_explicit_media_base() {
    let (safe_origin, server) = serve(vec![(
        "200 OK",
        r#"{"posts":[
        {"id":42,"rating":"s","files":{"meta":{"ext":"mp4","md5":"abcdef","has_sample":true}}}
    ]}"#,
    )])
    .await;
    let limiter = Arc::new(RecordingLimiter::default());
    let client = AsyncClient::with_config(
        USER_AGENT,
        ClientConfig {
            safe_origin: Some(safe_origin.clone()),
            static_media_base: Some("https://media.example/data/".into()),
            limiter: Some(limiter.clone()),
            ..Default::default()
        },
    )
    .unwrap();

    let posts = client
        .popular("2026-11-02", PopularScale::Day, true, Some(("user", "key")))
        .await
        .unwrap();

    assert_eq!(
        posts[0].preview,
        "https://media.example/data/preview/ab/cd/abcdef.jpg"
    );
    assert_eq!(
        posts[0].sample,
        "https://media.example/data/sample/ab/cd/abcdef.jpg"
    );
    assert_eq!(
        posts[0].video,
        "https://media.example/data/ab/cd/abcdef.mp4"
    );
    assert_eq!(
        posts[0].video_sources[0].url,
        "https://media.example/data/ab/cd/abcdef.mp4"
    );
    let requests = server.await.unwrap();
    assert!(!requests[0].contains("\r\nauthorization:"));
    assert_eq!(
        *limiter.0.lock().unwrap(),
        [LimiterEvent::Acquire(safe_origin)]
    );
}

#[tokio::test]
async fn redirects_are_reported_without_following_location() {
    let (origin, server) = serve(vec![("302 Found\r\nLocation: /redirect-target", "")]).await;
    let client = AsyncClient::with_base_url(USER_AGENT, &origin).unwrap();

    let error = client.post(42, Some(("user", "key"))).await.unwrap_err();

    assert_eq!(error.status(), Some(302));
    assert_eq!(server.await.unwrap().len(), 1);
}

#[tokio::test]
async fn settings_and_avatar_operations_acquire_quota_for_each_hop() {
    let (origin, server) = serve(vec![
        ("200 OK", "{}"),
        ("200 OK", r#"{"id":3,"name":"user","hide_comments":true}"#),
        ("200 OK", r#"{"avatar_id":42}"#),
        ("200 OK", r#"{"id":42,"rating":"s","files":{"preview":{"jpg":"https://media.example/avatar.jpg"}}}"#),
        ("200 OK", r#"[{"id":3,"avatar_id":42}]"#),
        ("200 OK", r#"{"posts":[{"id":42,"rating":"s","files":{"preview":{"jpg":"https://media.example/avatar.jpg"}}}]}"#),
    ]).await;
    let limiter = Arc::new(RecordingLimiter::default());
    let client = AsyncClient::with_base_url(USER_AGENT, &origin)
        .unwrap()
        .with_rate_limiter(limiter.clone());
    let changes = serde_json::json!({"hide_comments": true});

    assert!(
        client
            .update_settings(3, &changes, ("user", "key"))
            .await
            .unwrap()
            .hide_comments
    );
    assert_eq!(
        client
            .account_avatar(("user", "key"), true)
            .await
            .unwrap()
            .as_deref(),
        Some("https://media.example/avatar.jpg")
    );
    let previews = client.avatar_previews(&[3], true).await.unwrap();
    assert_eq!(previews[&3], "https://media.example/avatar.jpg");

    let requests = server.await.unwrap();
    assert!(requests[0].starts_with("PATCH /users/3.json "));
    assert!(requests[0].ends_with("user%5Bhide_comments%5D=true"));
    assert!(requests[1].starts_with("GET /users/me.json "));
    assert!(requests[2].starts_with("GET /users/me.json "));
    assert!(requests[3].starts_with("GET /posts/42.json?"));
    assert!(requests[4].starts_with("GET /users.json?"));
    assert!(requests[5].starts_with("GET /posts.json?"));
    assert_eq!(
        *limiter.0.lock().unwrap(),
        (0..6)
            .map(|_| LimiterEvent::Acquire(origin.clone()))
            .collect::<Vec<_>>()
    );
}

#[derive(Default)]
struct BlockSecondHop {
    attempts: AtomicUsize,
    waiting: Notify,
}

impl AsyncRateLimiter for BlockSecondHop {
    fn acquire<'a>(&'a self, _origin: &'a str) -> Pin<Box<dyn Future<Output = ()> + Send + 'a>> {
        Box::pin(async move {
            if self.attempts.fetch_add(1, Ordering::Relaxed) != 0 {
                self.waiting.notify_one();
                std::future::pending().await
            }
        })
    }
}

#[tokio::test]
async fn dropping_an_avatar_request_cancels_it_while_waiting_for_its_second_hop() {
    let (origin, server) = serve(vec![("200 OK", r#"{"avatar_id":42}"#)]).await;
    let limiter = Arc::new(BlockSecondHop::default());
    let client = AsyncClient::with_base_url(USER_AGENT, &origin)
        .unwrap()
        .with_rate_limiter(limiter.clone());

    tokio::select! {
        result = client.account_avatar(("user", "key"), false) => panic!("avatar request should wait for quota: {result:?}"),
        () = limiter.waiting.notified() => {}
    }

    let requests = server.await.unwrap();
    assert!(requests[0].starts_with("GET /users/me.json "));
}
