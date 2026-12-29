use std::collections::VecDeque;
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

use httpdate::fmt_http_date;
use serde_json::{json, Value};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{oneshot, Notify};
use tokio::time::{sleep, timeout, Instant};
use tokio_util::sync::CancellationToken;

use crate::limiter::{Buckets, SiteLimiter, REQUEST_CANCEL};
use crate::runtime::Bridge;

#[derive(Clone, Debug)]
struct RecordedRequest {
    method: String,
    target: String,
    authorization: Option<String>,
    body: String,
    at: Instant,
}

enum Reply {
    Json {
        status: u16,
        headers: Vec<(&'static str, String)>,
        body: String,
    },
    Raw {
        status: u16,
        headers: Vec<(&'static str, String)>,
        body: String,
    },
    StallHeaders {
        seen: Arc<Notify>,
    },
    StallBody {
        seen: Arc<Notify>,
        prefix: String,
    },
}

impl Reply {
    fn ok(body: Value) -> Self {
        Self::Json {
            status: 200,
            headers: Vec::new(),
            body: body.to_string(),
        }
    }

    fn status(status: u16, headers: Vec<(&'static str, String)>, body: impl Into<String>) -> Self {
        Self::Raw {
            status,
            headers,
            body: body.into(),
        }
    }
}

struct StubServer {
    base_url: String,
    requests: Arc<Mutex<Vec<RecordedRequest>>>,
    shutdown: Option<oneshot::Sender<()>>,
}

impl StubServer {
    async fn start<F>(handler: F) -> Self
    where
        F: Fn(&RecordedRequest) -> Reply + Send + Sync + 'static,
    {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let requests = Arc::new(Mutex::new(Vec::new()));
        let recorded = Arc::clone(&requests);
        let handler = Arc::new(handler);
        let (tx, mut rx) = oneshot::channel();
        tokio::spawn(async move {
            loop {
                tokio::select! {
                    _ = &mut rx => break,
                    accepted = listener.accept() => {
                        let Ok((stream, _)) = accepted else { break };
                        let recorded = Arc::clone(&recorded);
                        let handler = Arc::clone(&handler);
                        tokio::spawn(async move {
                            handle_connection(stream, recorded, handler).await;
                        });
                    }
                }
            }
        });
        Self {
            base_url: format!("http://127.0.0.1:{}", addr.port()),
            requests,
            shutdown: Some(tx),
        }
    }

    async fn queued(replies: Vec<Reply>) -> Self {
        let queue = Arc::new(Mutex::new(VecDeque::from(replies)));
        Self::start(move |_| {
            queue
                .lock()
                .unwrap()
                .pop_front()
                .unwrap_or_else(|| Reply::status(500, Vec::new(), "unexpected request"))
        })
        .await
    }

    fn requests(&self) -> Vec<RecordedRequest> {
        self.requests.lock().unwrap().clone()
    }
}

impl Drop for StubServer {
    fn drop(&mut self) {
        if let Some(tx) = self.shutdown.take() {
            let _ = tx.send(());
        }
    }
}

async fn handle_connection<F>(
    mut stream: TcpStream,
    recorded: Arc<Mutex<Vec<RecordedRequest>>>,
    handler: Arc<F>,
) where
    F: Fn(&RecordedRequest) -> Reply,
{
    let Some(req) = read_http_request(&mut stream).await else {
        return;
    };
    let reply = handler(&req);
    recorded.lock().unwrap().push(req);
    match reply {
        Reply::Json {
            status,
            headers,
            body,
        } => {
            write_response(
                &mut stream,
                status,
                "application/json",
                &headers,
                body.as_bytes(),
            )
            .await;
        }
        Reply::Raw {
            status,
            headers,
            body,
        } => {
            write_response(&mut stream, status, "text/plain", &headers, body.as_bytes()).await;
        }
        Reply::StallHeaders { seen } => {
            seen.notify_waiters();
            let mut sink = [0u8; 64];
            while let Ok(n) = stream.read(&mut sink).await {
                if n == 0 {
                    break;
                }
            }
        }
        Reply::StallBody { seen, prefix } => {
            let head = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1024\r\nConnection: close\r\n\r\n{prefix}"
            );
            let _ = stream.write_all(head.as_bytes()).await;
            let _ = stream.flush().await;
            seen.notify_waiters();
            let mut sink = [0u8; 64];
            while let Ok(n) = stream.read(&mut sink).await {
                if n == 0 {
                    break;
                }
            }
        }
    }
}

async fn read_http_request(stream: &mut TcpStream) -> Option<RecordedRequest> {
    let mut buf = Vec::with_capacity(1024);
    let mut chunk = [0u8; 1024];
    let header_end = loop {
        let n = stream.read(&mut chunk).await.ok()?;
        if n == 0 {
            return None;
        }
        buf.extend_from_slice(&chunk[..n]);
        if let Some(pos) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break pos + 4;
        }
    };
    let head = String::from_utf8_lossy(&buf[..header_end - 4]);
    let mut lines = head.split("\r\n");
    let request_line = lines.next()?;
    let mut parts = request_line.split_whitespace();
    let method = parts.next()?.to_owned();
    let target = parts.next()?.to_owned();
    let mut authorization = None;
    let mut content_length = 0usize;
    for line in lines {
        if let Some((name, value)) = line.split_once(':') {
            let name = name.trim();
            let value = value.trim();
            if name.eq_ignore_ascii_case("authorization") {
                authorization = Some(value.to_owned());
            } else if name.eq_ignore_ascii_case("content-length") {
                content_length = value.parse().unwrap_or(0);
            }
        }
    }
    let mut body = buf[header_end..].to_vec();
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
        authorization,
        body: String::from_utf8_lossy(&body).into_owned(),
        at: Instant::now(),
    })
}

async fn write_response(
    stream: &mut TcpStream,
    status: u16,
    content_type: &str,
    headers: &[(&'static str, String)],
    body: &[u8],
) {
    let reason = match status {
        200 => "OK",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        410 => "Gone",
        412 => "Precondition Failed",
        422 => "Unprocessable Entity",
        429 => "Too Many Requests",
        500 => "Internal Server Error",
        503 => "Service Unavailable",
        _ => "Status",
    };
    let mut resp = format!(
        "HTTP/1.1 {status} {reason}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n",
        body.len()
    );
    for (name, value) in headers {
        resp.push_str(&format!("{name}: {value}\r\n"));
    }
    resp.push_str("\r\n");
    let _ = stream.write_all(resp.as_bytes()).await;
    let _ = stream.write_all(body).await;
    let _ = stream.flush().await;
}

#[test]
fn loopback_http_is_only_available_through_explicit_test_constructors() {
    let origin = "http://127.0.0.1:1";
    assert!(e621_api::AsyncClient::with_base_url(crate::USER_AGENT, origin).is_err());
    assert!(blep_api::AsyncClient::with_base_url(crate::USER_AGENT, origin).is_err());
    assert!(floofgens_api::AsyncClient::with_base_url(crate::USER_AGENT, origin).is_err());
    assert!(e621_api::AsyncClient::with_test_base_url(crate::USER_AGENT, origin).is_ok());
    assert!(blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, origin).is_ok());
    assert!(floofgens_api::AsyncClient::with_test_base_url(crate::USER_AGENT, origin).is_ok());
}

const UNUSED_ORIGIN: &str = "http://127.0.0.1:1";

fn e621_client(base_url: &str) -> e621_api::AsyncClient {
    e621_api::AsyncClient::with_test_base_url(crate::USER_AGENT, base_url).unwrap()
}

fn test_bridge(e621: e621_api::AsyncClient, blep_url: &str, spacing: Duration) -> Bridge {
    Bridge::with_clients(
        e621,
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, blep_url).unwrap(),
        floofgens_client(UNUSED_ORIGIN),
        spacing,
    )
}

fn dead_bridge() -> Bridge {
    test_bridge(e621_client(UNUSED_ORIGIN), UNUSED_ORIGIN, Duration::ZERO)
}

fn e621_client_with_safe(base_url: &str, safe_origin: &str) -> e621_api::AsyncClient {
    let mut config = e621_api::ClientConfig::new(base_url);
    config.safe_origin = Some(safe_origin.to_owned());
    config.static_media_base = Some(format!("{base_url}/data"));
    e621_api::AsyncClient::with_test_config(crate::USER_AGENT, config).unwrap()
}

fn sample_e621_post(id: u64, rating: &str) -> Value {
    json!({
        "id": id,
        "uploader_id": 5,
        "uploader_name": "uploader",
        "files": {
            "meta": { "ext": "png", "md5": "abc", "has_sample": true },
            "original": { "width": 800, "height": 600, "size": 1234, "url": format!("https://cdn.example/{id}.png") },
            "preview": { "jpg": format!("https://cdn.example/{id}_prev.jpg") },
            "sample": { "jpg": format!("https://cdn.example/{id}_sample.jpg") }
        },
        "stats": { "score": { "total": 12 }, "fav_count": 7, "is_favorited": true },
        "rating": rating,
        "tags": { "artist": ["fox_artist"], "general": ["smile", "fox"] },
        "description": "hello",
        "pools": [9],
        "relationships": { "parent_id": 3, "children": [10, 11] },
        "has": { "notes": true }
    })
}

fn sample_blep_post(id: u64, rating: &str) -> Value {
    json!({
        "id": id,
        "uploader_id": 8,
        "uploader_name": "blep_user",
        "file": { "width": 1280, "height": 720, "ext": "webm", "size": 9001, "url": format!("https://blep.example/{id}.webm") },
        "preview": { "url": null, "alt": format!("https://blep.example/{id}_prev.jpg") },
        "sample": {
            "has": true,
            "url": format!("https://blep.example/{id}_sample.jpg"),
            "alternates": {
                "original": { "url": format!("https://blep.example/{id}.webm"), "width": 1280, "height": 720, "codec": "vp9", "size": 9001 },
                "variants": { "mp4": { "url": format!("https://blep.example/{id}.mp4"), "width": 1280, "height": 720, "codec": "h264", "size": 4500 } },
                "samples": {
                    "480p": { "url": format!("https://blep.example/{id}_480p.mp4"), "width": 854, "height": 480, "codec": "h264", "size": 2000 },
                    "720p": { "url": format!("https://blep.example/{id}_720p.mp4"), "width": 1280, "height": 720, "codec": "h264", "size": 3000 }
                }
            }
        },
        "score": { "total": 42 },
        "fav_count": 19,
        "rating": rating,
        "tags": { "copyright": ["demo"], "artist": ["painter"], "general": ["sky"] },
        "description": "blep desc",
        "is_favorited": false,
        "pools": [4],
        "relationships": { "parent_id": null, "children": [] },
        "has_notes": false
    })
}

fn sample_settings(id: u64, name: &str, avatar_id: Option<u64>) -> Value {
    json!({
        "id": id,
        "name": name,
        "avatar_id": avatar_id,
        "profile_about": "about",
        "profile_artinfo": "artinfo",
        "blacklisted_tags": "bad",
        "blacklist_users": false,
        "enable_safe_mode": true,
        "comment_threshold": -5,
        "hide_comments": true,
        "description_collapsed_initially": false,
        "show_post_statistics": true
    })
}

async fn request(bridge: &Bridge, id: i64, site: &str, op: &str, auth: (&str, &str)) -> Value {
    serde_json::to_value(bridge.request(id, site, op, auth).await).unwrap()
}

fn error(code: &str, status: Option<u16>, retry_after_ms: Option<u64>) -> Value {
    json!({"err": {"code": code, "http_status": status, "retry_after_ms": retry_after_ms}})
}

#[tokio::test]
async fn profile_lookup_preserves_identity_and_unknown_counts_on_each_site() {
    let server = StubServer::start(|request| {
        if request.target == "/users/77.json" {
            Reply::ok(json!({
                "id": 77, "name": "Canonical", "profile_about": null, "profile_artinfo": null, "comment_count": 0
            }))
        } else {
            Reply::status(404, vec![], "missing")
        }
    }).await;
    let bridge = Bridge::with_clients(
        e621_client(&server.base_url),
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, &server.base_url).unwrap(),
        floofgens_client(&server.base_url),
        Duration::ZERO,
    );
    for (n, site) in ["e621", "blep", "floofgens"].iter().enumerate() {
        let value = request(
            &bridge,
            n as i64 + 10,
            site,
            r#"{"op":"user_profile","id":77}"#,
            ("", ""),
        )
        .await;
        assert_eq!(value["ok"]["id"], 77);
        assert_eq!(value["ok"]["name"], "Canonical");
        assert_eq!(value["ok"]["post_upload_count"], Value::Null);
        assert_eq!(value["ok"]["comment_count"], 0);
        assert_eq!(value["ok"]["profile_about"], "");
        assert_eq!(value["ok"]["profile_artinfo"], "");
    }
    assert!(server.requests().iter().all(|r| r.authorization.is_none()));
    let bad = request(
        &bridge,
        20,
        "e621",
        r#"{"op":"user_profile","id":0}"#,
        ("", ""),
    )
    .await;
    assert_eq!(bad, error("bad_request", None, None));
}

#[tokio::test]
async fn profile_entry_ids_and_authenticated_profile_are_scoped_to_the_viewer() {
    let server = StubServer::start(|request| {
        if request.target.starts_with("/pools/9.json") {
            Reply::ok(json!({"id":9,"name":"Series","creator_name":"Owner","creator_id":77}))
        } else if request.target.starts_with("/pools/10.json") {
            Reply::ok(json!({"id":10,"name":"Series","creator_name":"Legacy"}))
        } else if request.target.starts_with("/comments.json") {
            Reply::ok(json!([{"id":9,"post_id":4,"creator_name":"Legacy","created_at":"t","score":2,"is_hidden":false,"body":"Text"}]))
        } else if request.target == "/users/77.json" && request.authorization.is_some() {
            Reply::ok(json!({
                "id":77, "name":"Owner", "avatar_id":42, "is_banned":true,
                "post_upload_count":3, "favorite_count":7, "profile_artinfo":"Art",
                "profile_about":"Bio", "level":50, "created_at":"2026-12-01T00:00:00Z"
            }))
        } else if request.target == "/users/78.json" {
            Reply::ok(json!({"id":77,"name":"Wrong"}))
        } else {
            Reply::status(404, vec![], "missing")
        }
    }).await;
    let bridge = Bridge::with_clients(
        e621_client(&server.base_url),
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, &server.base_url).unwrap(),
        floofgens_client(&server.base_url),
        Duration::ZERO,
    );
    for (index, site) in ["e621", "blep", "floofgens"].into_iter().enumerate() {
        let n = index as i64 * 10 + 1;
        let guest = ("", "");
        let pool = request(&bridge, n, site, r#"{"op":"pool","id":9}"#, guest).await;
        assert_eq!(pool["ok"]["creator_id"], 77, "{site} {pool}");
        let legacy = request(&bridge, n + 1, site, r#"{"op":"pool","id":10}"#, guest).await;
        assert_eq!(legacy["ok"]["creator_name"], "Legacy");
        assert!(legacy["ok"]["creator_id"].is_null());
        let comments = request(
            &bridge,
            n + 2,
            site,
            r#"{"op":"comments","post_id":4,"page":1}"#,
            guest,
        )
        .await;
        assert_eq!(comments["ok"][0]["creator_id"], 0, "{site} {comments}");
        let user = request(
            &bridge,
            n + 3,
            site,
            r#"{"op":"user_profile","id":77}"#,
            ("viewer", "test"),
        )
        .await;
        assert_eq!(user["ok"]["favorite_count"], 7, "{site} {user}");
        assert_eq!(user["ok"]["profile_artinfo"], "Art");
        assert_eq!(user["ok"]["is_banned"], true);
        assert_eq!(
            user["ok"]["avatar_id"].as_u64(),
            (site == "e621").then_some(42)
        );
        assert!(user["ok"].get("level").is_none());
        let mismatch = request(
            &bridge,
            n + 4,
            site,
            r#"{"op":"user_profile","id":78}"#,
            guest,
        )
        .await;
        assert_eq!(mismatch, error("decode", None, None));
    }
    assert_eq!(server.requests().len(), 15);
}

#[tokio::test]
async fn post_vote_detail_distinguishes_unknown_from_neutral_on_each_site() {
    for (site, mut post) in [
        ("e621", sample_e621_post(12, "s")),
        ("blep", sample_blep_post(12, "s")),
        ("floofgens", sample_floofgens_image(12, "s")),
    ] {
        let wrap = |post: &Value| match site {
            "blep" => json!({"post": post}),
            _ => post.clone(),
        };
        let mut replies = vec![Reply::ok(wrap(&post))];
        for vote in [0, -1, 1] {
            if site == "blep" {
                post["vote"] = json!(vote);
            } else {
                post["stats"]["vote"] = json!(vote);
            }
            replies.push(Reply::ok(wrap(&post)));
        }
        let server = StubServer::queued(replies).await;
        let bridge = vote_bridge(&server.base_url);
        for (id, vote) in [None, Some(0), Some(-1), Some(1)].into_iter().enumerate() {
            let result = request(
                &bridge,
                id as i64 + 1,
                site,
                r#"{"op":"post","id":12}"#,
                ("member", "key"),
            )
            .await;
            assert_eq!(result["ok"]["id"], 12, "{site}: {result}");
            assert_eq!(
                result["ok"].get("vote"),
                Some(&json!(vote)),
                "{site}: {result}"
            );
        }
        assert!(server
            .requests()
            .iter()
            .all(|req| req.authorization.is_some()));
    }
}

#[tokio::test]
async fn post_vote_writes_and_explicit_undo_use_authenticated_site_contracts() {
    for site in ["e621", "blep", "floofgens"] {
        let server = StubServer::queued(vec![
            Reply::ok(json!({"score": 13, "up": 15, "down": -2, "our_score": 1})),
            Reply::ok(json!({"score": 11, "up": 14, "down": -3, "our_score": -1})),
            Reply::ok(json!({})),
            Reply::status(429, vec![("Retry-After", "3".to_owned())], "limited"),
        ])
        .await;
        let bridge = vote_bridge(&server.base_url);
        let auth = ("member", "key");
        assert_eq!(
            request(
                &bridge,
                1,
                site,
                r#"{"op":"post_vote","id":12,"direction":1}"#,
                auth
            )
            .await["ok"],
            json!({"score":13,"direction":1})
        );
        assert_eq!(
            request(
                &bridge,
                2,
                site,
                r#"{"op":"post_vote","id":12,"direction":-1}"#,
                auth
            )
            .await["ok"],
            json!({"score":11,"direction":-1})
        );
        assert_eq!(
            request(
                &bridge,
                3,
                site,
                r#"{"op":"post_vote","id":12,"direction":0}"#,
                auth
            )
            .await["ok"],
            json!({})
        );
        assert_eq!(
            request(
                &bridge,
                4,
                site,
                r#"{"op":"post_vote","id":12,"direction":1}"#,
                auth
            )
            .await,
            error("limited", Some(429), Some(3000))
        );
        assert_eq!(
            request(
                &bridge,
                5,
                site,
                r#"{"op":"post_vote","id":12,"direction":1}"#,
                ("", "")
            )
            .await,
            error("auth", None, None)
        );
        assert_eq!(
            request(
                &bridge,
                6,
                site,
                r#"{"op":"post_vote","id":0,"direction":1}"#,
                auth
            )
            .await,
            error("bad_request", None, None)
        );
        assert_eq!(
            request(
                &bridge,
                7,
                site,
                r#"{"op":"post_vote","id":12,"direction":2}"#,
                auth
            )
            .await,
            error("bad_request", None, None)
        );
        let calls = server.requests();
        assert_eq!(calls.len(), 4);
        assert!(calls.iter().all(|call| call.authorization.is_some()));
        assert_eq!(calls[0].method, "POST");
        assert!(calls[0].target.contains("score=1") && calls[0].target.contains("no_unvote=true"));
        assert!(calls[1].target.contains("score=-1") && calls[1].target.contains("no_unvote=true"));
        assert_eq!(calls[2].method, "DELETE");
        assert_eq!(calls[2].target, "/posts/12/votes.json");
    }
}

#[tokio::test]
async fn post_vote_retains_full_retry_after_without_replaying() {
    for site in ["e621", "blep", "floofgens"] {
        let server = StubServer::queued(vec![Reply::status(
            503,
            vec![("Retry-After", "120".to_owned())],
            "unavailable",
        )])
        .await;
        let bridge = vote_bridge(&server.base_url);
        let result = request(
            &bridge,
            1,
            site,
            r#"{"op":"post_vote","id":12,"direction":-1}"#,
            ("member", "key"),
        )
        .await;
        assert_eq!(result, error("limited", Some(503), Some(120_000)), "{site}");
        assert_eq!(server.requests().len(), 1);
    }
}

#[tokio::test]
async fn hide_comment_requires_member_post_and_confirmed_target_on_each_site() {
    let auth = ("member", "key");
    let hide = r#"{"op":"hide_comment","id":12}"#;
    for site in ["e621", "blep", "floofgens"] {
        let row = |id, hidden| {
            json!({"id":id, "post_id":4, "creator_id":7, "creator_name":"Artist",
            "body":"Private", "created_at":"then", "score":4, "is_hidden":hidden, "vote":0})
        };
        let server = StubServer::queued(vec![
            Reply::ok(row(12, true)),
            Reply::ok(row(13, true)),
            Reply::ok(row(12, false)),
            Reply::status(204, vec![], ""),
            Reply::ok(json!({"success":false})),
            Reply::status(403, vec![], "denied"),
            Reply::status(429, vec![("Retry-After", "121".to_owned())], "limited"),
        ])
        .await;
        let bridge = vote_bridge(&server.base_url);
        assert_eq!(
            request(&bridge, 1, site, hide, ("", "")).await,
            error("auth", None, None)
        );
        assert_eq!(
            request(&bridge, 2, site, r#"{"op":"hide_comment","id":0}"#, auth).await,
            error("bad_request", None, None)
        );
        let confirmed = request(&bridge, 3, site, hide, auth).await;
        assert_eq!(confirmed["ok"]["id"], 12, "{site}: {confirmed}");
        assert_eq!(confirmed["ok"]["is_hidden"], true);
        assert_eq!(confirmed["ok"]["body"], "");
        for id in 4..=7 {
            let result = request(&bridge, id, site, hide, auth).await;
            assert!(result.get("err").is_some(), "{site}: {result}");
        }
        assert_eq!(
            request(&bridge, 8, site, hide, auth).await,
            error("denied", Some(403), None)
        );
        assert_eq!(
            request(&bridge, 9, site, hide, auth).await,
            error("limited", Some(429), Some(121_000))
        );
        let calls = server.requests();
        assert_eq!(calls.len(), 7);
        for call in calls {
            assert_eq!(call.method, "POST");
            assert_eq!(call.target, "/comments/12/hide.json");
            assert!(call.authorization.is_some() && call.body.is_empty());
        }
    }
}
#[tokio::test]
async fn comment_vote_and_authenticated_detail_on_each_site() {
    let auth = ("member", "key");
    let up = r#"{"op":"comment_vote","id":12,"direction":1}"#;
    let down = r#"{"op":"comment_vote","id":12,"direction":-1}"#;
    let undo = r#"{"op":"comment_vote","id":12,"direction":0}"#;
    let detail = r#"{"op":"comment","id":12}"#;
    for site in ["e621", "blep", "floofgens"] {
        let mut row = json!({"id":12, "post_id":4, "creator_id":7, "creator_name":"Artist",
            "body":"Hi", "created_at":"then", "score":4, "is_hidden":false, "is_sticky":true,
            "warning_type":"warning", "updated_at":"now"});
        let unknown = Reply::ok(row.clone());
        row["vote"] = json!(0);
        let server = StubServer::queued(vec![
            Reply::ok(json!({"score":5,"our_score":1})),
            Reply::ok(json!({"score":3,"our_score":-1})),
            Reply::status(204, vec![], ""),
            Reply::ok(row),
            unknown,
            Reply::status(422, vec![], "locked"),
            Reply::status(503, vec![("Retry-After", "120".to_owned())], "limited"),
        ])
        .await;
        let bridge = vote_bridge(&server.base_url);
        assert_eq!(
            request(&bridge, 1, site, up, auth).await["ok"],
            json!({"score":5,"direction":1}),
            "{site}"
        );
        assert_eq!(
            request(&bridge, 2, site, down, auth).await["ok"],
            json!({"score":3,"direction":-1})
        );
        assert_eq!(request(&bridge, 3, site, undo, auth).await["ok"], json!({}));
        let read = request(&bridge, 4, site, detail, auth).await;
        assert_eq!(read["ok"]["vote"], 0, "{read}");
        assert_eq!(read["ok"]["creator_id"], 7);
        assert_eq!(read["ok"]["is_sticky"], true);
        assert_eq!(read["ok"]["warning_type"], "warning");
        assert_eq!(read["ok"]["updated_at"], "now");
        let absent = request(&bridge, 5, site, detail, auth).await;
        assert_eq!(absent["ok"]["id"], 12);
        assert!(absent["ok"]["vote"].is_null());
        assert_eq!(
            request(&bridge, 6, site, up, auth).await,
            error("bad_request", Some(422), None)
        );
        assert_eq!(
            request(&bridge, 7, site, undo, auth).await,
            error("limited", Some(503), Some(120_000))
        );
        assert_eq!(
            request(&bridge, 8, site, undo, ("", "")).await,
            error("auth", None, None)
        );
        for invalid in [
            r#"{"op":"comment","id":0}"#,
            r#"{"op":"comment_vote","id":0,"direction":1}"#,
            r#"{"op":"comment_vote","id":12,"direction":2}"#,
        ] {
            assert_eq!(
                request(&bridge, 9, site, invalid, auth).await,
                error("bad_request", None, None)
            );
        }
        let calls = server.requests();
        assert_eq!(calls.len(), 7);
        assert!(calls.iter().all(|call| call.authorization.is_some()));
        for (call, score) in calls.iter().zip([1, -1]) {
            assert_eq!(call.method, "POST");
            assert!(call.target.starts_with("/comments/12/votes.json?"));
            assert!(
                call.target.contains(&format!("score={score}"))
                    && call.target.contains("no_unvote=true")
            );
        }
        assert_eq!(calls[2].method, "DELETE");
        assert_eq!(calls[2].target, "/comments/12/votes.json");
        assert_eq!(calls[3].method, "GET");
        assert_eq!(calls[3].target, "/comments/12.json");
    }
}
fn vote_bridge(url: &str) -> Bridge {
    Bridge::with_clients(
        e621_client(url),
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, url).unwrap(),
        floofgens_client(url),
        Duration::ZERO,
    )
}

#[tokio::test]
async fn validates_structured_requests_and_short_circuits_blank_artists() {
    let bridge = dead_bridge();
    for (id, (site, op, auth, expected)) in [
        (
            "e621",
            r#"{"op":"artist_suggestions","prefix":" ** "}"#,
            ("", ""),
            json!({"ok": []}),
        ),
        (
            "blep",
            r#"{"op":"artist_suggestions","prefix":" \t "}"#,
            ("", ""),
            json!({"ok": []}),
        ),
        (
            "blep",
            r#"{"op":"artist_suggestions","prefix":""}"#,
            ("person", ""),
            error("auth", None, None),
        ),
        (
            "unknown",
            r#"{"op":"verify"}"#,
            ("person", "key"),
            error("bad_request", None, None),
        ),
        ("blep", "{", ("", ""), error("bad_request", None, None)),
        (
            "e621",
            r#"{"op":"notes","post_id":0}"#,
            ("", ""),
            error("bad_request", None, None),
        ),
        (
            "blep",
            r#"{"op":"search","tags":"","page":1,"limit":0}"#,
            ("", ""),
            error("bad_request", None, None),
        ),
        (
            "e621",
            r#"{"op":"comments","post_id":1,"page":0}"#,
            ("", ""),
            error("bad_request", None, None),
        ),
        (
            "e621",
            r#"{"op":"pools","page":1,"limit":10,"order":"score"}"#,
            ("", ""),
            error("bad_request", None, None),
        ),
        (
            "blep",
            r#"{"op":"save_settings","id":1,"changes":[]}"#,
            ("person", "key"),
            error("bad_request", None, None),
        ),
        (
            "e621",
            r#"{"op":"favorites","page":1,"limit":10,"safe_only":false}"#,
            ("", ""),
            error("auth", None, None),
        ),
        (
            "e621",
            r#"{"op":"account_avatar","safe_only":false}"#,
            ("", ""),
            error("auth", None, None),
        ),
        (
            "blep",
            r#"{"op":"account_avatar","safe_only":false}"#,
            ("", ""),
            error("unsupported", None, None),
        ),
        (
            "blep",
            r#"{"op":"avatar_previews","ids":[],"safe_only":false}"#,
            ("", ""),
            error("unsupported", None, None),
        ),
    ]
    .into_iter()
    .enumerate()
    {
        assert_eq!(
            request(&bridge, id as i64, site, op, auth).await,
            expected,
            "{site} {op}"
        );
    }
}

#[tokio::test]
async fn update_comment_patches_only_the_validated_body_on_each_site() {
    let auth = ("member", "key");
    let edit =
        |id: u64, body: &str| json!({"op":"update_comment", "id":id, "body":body}).to_string();
    let op = edit(12, "  [b]Hello[/b]\r\n& you  ");
    for site in ["e621", "blep", "floofgens"] {
        let server = StubServer::queued(vec![
            Reply::status(204, vec![], ""),
            Reply::ok(json!({"id":12, "body":"changed"})),
            Reply::status(422, vec![], "invalid"),
            Reply::status(503, vec![("Retry-After", "120".to_owned())], "limited"),
        ])
        .await;
        let bridge = vote_bridge(&server.base_url);
        assert_eq!(
            request(&bridge, 1, site, &op, ("", "")).await,
            error("auth", None, None)
        );
        for invalid in [
            edit(0, "wrong"),
            edit(12, " \n"),
            edit(12, &"x".repeat(10_001)),
        ] {
            assert_eq!(
                request(&bridge, 2, site, &invalid, auth).await,
                error("bad_request", None, None)
            );
        }
        assert_eq!(
            request(&bridge, 3, site, &op, auth).await["ok"],
            json!({}),
            "{site}"
        );
        assert_eq!(
            request(&bridge, 4, site, &edit(12, &"x".repeat(10_000)), auth).await["ok"],
            json!({})
        );
        assert_eq!(
            request(&bridge, 5, site, &op, auth).await,
            error("bad_request", Some(422), None)
        );
        assert_eq!(
            request(&bridge, 6, site, &op, auth).await,
            error("limited", Some(503), Some(120_000))
        );
        let calls = server.requests();
        assert_eq!(calls.len(), 4);
        for call in &calls {
            assert_eq!(call.method, "PATCH");
            assert_eq!(call.target, "/comments/12.json");
            assert!(call.authorization.is_some());
        }
        assert_eq!(
            calls[0].body,
            "comment%5Bbody%5D=%5Bb%5DHello%5B%2Fb%5D%0A%26+you"
        );
    }
}

#[tokio::test]
async fn ambiguous_comment_update_is_never_replayed() {
    let server = StubServer::start(|_| Reply::status(200, Vec::new(), "not json")).await;
    let bridge = vote_bridge(&server.base_url);
    for (id, site) in [(1, "e621"), (2, "blep"), (3, "floofgens")] {
        let result = request(
            &bridge,
            id,
            site,
            r#"{"op":"update_comment","id":12,"body":"once"}"#,
            ("u", "k"),
        )
        .await;
        assert_eq!(result["err"]["code"], "decode", "{site}: {result}");
    }
    let calls = server.requests();
    assert_eq!(calls.len(), 3);
    assert!(calls
        .iter()
        .all(|call| call.method == "PATCH" && call.target == "/comments/12.json"));
}

#[tokio::test]
async fn quote_creates_one_authenticated_flat_comment_on_each_site() {
    const BODY: &str = "[quote]\"A\":/users/7 said:\nHi & bye\n[/quote]\n\nReply";
    let server = StubServer::start(|_| {
        Reply::status(
            201,
            Vec::new(),
            json!({"id": 41, "post_id": 12, "creator_id": 17, "creator_name": "Artist",
                "created_at": "2026-01-01", "score": 0, "is_hidden": false, "is_sticky": false, "body": BODY})
            .to_string(),
        )
    })
    .await;
    let bridge = Bridge::with_clients(
        e621_client(&server.base_url),
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, &server.base_url).unwrap(),
        floofgens_client(&server.base_url),
        Duration::ZERO,
    );
    let create = |body: &str| json!({"op":"create_comment", "post_id":12, "body":body}).to_string();
    let auth = ("Artist", "secret");
    let quote = create(&BODY.replace('\n', "\r\n"));
    let too_long = create(&"a".repeat(10_001));
    for (id, site) in [(1, "e621"), (4, "blep"), (7, "floofgens")] {
        assert_eq!(
            request(&bridge, id, site, &quote, ("", "")).await,
            error("auth", None, None)
        );
        assert_eq!(
            request(&bridge, id + 1, site, &too_long, auth).await,
            error("bad_request", None, None)
        );
        let created = request(&bridge, id + 2, site, &quote, auth).await;
        assert_eq!(created["ok"]["body"], BODY, "{site}: {created}");
    }
    let requests = server.requests();
    assert_eq!(requests.len(), 3);
    for req in requests {
        assert_eq!(req.method, "POST");
        assert_eq!(req.target, "/comments.json");
        assert!(req.authorization.is_some());
        assert_eq!(
            req.body,
            concat!(
                "comment%5Bpost_id%5D=12&comment%5Bbody%5D=%5Bquote%5D%22A%22%3A%2Fusers%2F7+said%3A",
                "%0AHi+%26+bye%0A%5B%2Fquote%5D%0A%0AReply"
            )
        );
    }
}

#[tokio::test]
async fn ambiguous_comment_create_does_not_replay() {
    let server = StubServer::start(|_| Reply::status(200, Vec::new(), "not a comment")).await;
    let bridge = Bridge::with_clients(
        e621_client(&server.base_url),
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, &server.base_url).unwrap(),
        floofgens_client(&server.base_url),
        Duration::ZERO,
    );
    for (id, site) in [(1, "e621"), (2, "blep"), (3, "floofgens")] {
        let result = request(
            &bridge,
            id,
            site,
            r#"{"op":"create_comment","post_id":12,"body":"once"}"#,
            ("u", "k"),
        )
        .await;
        assert_eq!(result["err"]["code"], "decode", "{site}: {result}");
    }
    assert_eq!(server.requests().len(), 3);
}

#[tokio::test]
async fn e621_adapter_covers_structured_ops_and_safe_origin_stripping() {
    let main = StubServer::start(|req| {
        if req.target.starts_with("/posts.json") {
            Reply::ok(json!({"posts": [sample_e621_post(12, "s")]}))
        } else if req.target.starts_with("/posts/12.json") {
            Reply::ok(sample_e621_post(12, "s"))
        } else if req.target.starts_with("/users.json") {
            Reply::ok(json!([{"id": 17, "avatar_id": 12}, {"id": 23, "avatar_id": null}]))
        } else if req.target.starts_with("/users/17.json") && req.method == "PATCH" {
            Reply::ok(json!({}))
        } else if req.target.starts_with("/users/17.json") {
            Reply::ok(sample_settings(17, "Artist", Some(12)))
        } else if req.target.starts_with("/users/me.json") {
            Reply::ok(sample_settings(17, "Artist", Some(12)))
        } else if req.target.starts_with("/tags.json") && req.target.contains("search%5Bname%5D=") {
            Reply::ok(json!([{"name": "fox", "post_count": 42}]))
        } else if req.target.starts_with("/tags.json") && req.target.contains("search%5Bcategory%5D=1") {
            Reply::ok(json!([{"id": 18, "name": "fox_artist", "category": 1, "post_count": 9}]))
        } else if req.target.starts_with("/tags.json") {
            Reply::ok(json!([{"name": "fox", "post_count": 42}]))
        } else if req.target.starts_with("/notes.json") {
            Reply::ok(json!([{"id": 1, "post_id": 12, "x": 10, "y": 20, "width": 30, "height": 40, "is_active": true, "body": "hi", "creator_name": "tr", "creator_id": 2, "created_at": "2026-01-01", "updated_at": null, "version": 1}]))
        } else if req.target.starts_with("/pools.json") {
            Reply::ok(json!([{"id": 9, "name": "Series", "description": "d", "category": "series", "is_active": true, "post_count": 1, "post_ids": [12], "created_at": null, "updated_at": null, "creator_name": "me"}]))
        } else if req.target.starts_with("/pools/9.json") {
            Reply::ok(json!({"id": 9, "name": "Series", "description": "d", "category": "series", "is_active": true, "post_count": 1, "post_ids": [12], "created_at": null, "updated_at": null, "creator_name": "me"}))
        } else if req.target.starts_with("/comments.json") && req.method == "POST" {
            Reply::ok(json!({"id": 50, "post_id": 12, "creator_id": 17, "creator_name": "Artist", "created_at": "2026-01-01", "score": 0, "is_hidden": false, "body": "Thanks!"}))
        } else if req.target.starts_with("/comments.json") {
            Reply::ok(json!([{"id": 50, "post_id": 12, "creator_id": 17, "creator_name": "Artist", "created_at": "2026-01-01", "score": 3, "is_hidden": false, "body": "Thanks!"}]))
        } else if req.target.starts_with("/favorites.json") && req.method == "POST" {
            Reply::ok(json!({}))
        } else {
            Reply::status(404, Vec::new(), "not found")
        }
    }).await;
    let safe = StubServer::start(|req| {
        if req.target.starts_with("/popular.json") {
            Reply::ok(json!({"posts": [sample_e621_post(1, "s"), sample_e621_post(2, "e")]}))
        } else {
            Reply::status(404, Vec::new(), "not found")
        }
    })
    .await;

    let bridge = test_bridge(
        e621_client_with_safe(&main.base_url, &safe.base_url),
        UNUSED_ORIGIN,
        Duration::ZERO,
    );
    let auth = ("Artist", "secret");

    assert_eq!(
        request(
            &bridge,
            1,
            "e621",
            r#"{"op":"search","tags":"fox","page":1,"limit":10}"#,
            auth
        )
        .await["ok"][0]["id"],
        12
    );
    let popular = request(
        &bridge,
        2,
        "e621",
        r#"{"op":"popular","scale":"day","date":"2026-12-22","safe_only":true}"#,
        auth,
    )
    .await;
    assert_eq!(popular["ok"].as_array().unwrap().len(), 1);
    assert_eq!(popular["ok"][0]["id"], 1);
    assert!(
        safe.requests()[0].authorization.is_none(),
        "credentials must not leak to safe_origin"
    );

    assert_eq!(
        request(
            &bridge,
            3,
            "e621",
            r#"{"op":"account_avatar","safe_only":true}"#,
            auth
        )
        .await,
        json!({"ok": "https://cdn.example/12_prev.jpg"})
    );
    assert_eq!(
        request(
            &bridge,
            4,
            "e621",
            r#"{"op":"avatar_previews","ids":[17,23],"safe_only":true}"#,
            ("", "")
        )
        .await,
        json!({"ok": {"17": "https://cdn.example/12_prev.jpg"}})
    );
    assert_eq!(
        request(
            &bridge,
            5,
            "e621",
            r#"{"op":"tag_counts","tags":["fox"]}"#,
            ("", "")
        )
        .await,
        json!({"ok": {"fox": 42}})
    );
    assert_eq!(
        request(&bridge, 6, "e621", r#"{"op":"post","id":12}"#, auth).await["ok"]["uploader_name"],
        "uploader"
    );
    assert_eq!(
        request(&bridge, 7, "e621", r#"{"op":"notes","post_id":12}"#, auth).await["ok"][0]["body"],
        "hi"
    );
    assert_eq!(request(&bridge, 8, "e621", r#"{"op":"pools","name_matches":"  ","description_matches":null,"category":"series","order":"updated_at","page":1,"limit":20}"#, auth).await["ok"][0]["id"], 9);
    assert_eq!(
        request(&bridge, 9, "e621", r#"{"op":"pool","id":9}"#, auth).await["ok"]["name"],
        "Series"
    );
    assert_eq!(
        request(
            &bridge,
            10,
            "e621",
            r#"{"op":"comments","post_id":12,"page":1}"#,
            auth
        )
        .await["ok"][0]["score"],
        3
    );
    assert_eq!(
        request(
            &bridge,
            11,
            "e621",
            r#"{"op":"create_comment","post_id":12,"body":"Thanks!"}"#,
            auth
        )
        .await["ok"]["body"],
        "Thanks!"
    );
    assert_eq!(
        request(
            &bridge,
            12,
            "e621",
            r#"{"op":"suggestions","prefix":"fox"}"#,
            ("", "")
        )
        .await,
        json!({"ok": ["fox"]})
    );
    assert_eq!(
        request(
            &bridge,
            13,
            "e621",
            r#"{"op":"artist_suggestions","prefix":"Fox Artist"}"#,
            auth
        )
        .await,
        json!({"ok": ["fox_artist"]})
    );
    assert_eq!(
        request(&bridge, 14, "e621", r#"{"op":"settings"}"#, auth).await["ok"]["avatar_id"],
        12
    );
    assert_eq!(
        request(
            &bridge,
            15,
            "e621",
            r#"{"op":"save_settings","id":17,"changes":{"hide_comments":true}}"#,
            auth
        )
        .await["ok"]["id"],
        17
    );
    assert_eq!(
        request(&bridge, 16, "e621", r#"{"op":"verify"}"#, auth).await,
        json!({"ok": {"id": 17, "name": "Artist"}})
    );
    assert_eq!(
        request(
            &bridge,
            17,
            "e621",
            r#"{"op":"favorites","page":1,"limit":10,"safe_only":true}"#,
            auth
        )
        .await["ok"]["posts"][0]["id"],
        12
    );
    assert_eq!(
        request(
            &bridge,
            18,
            "e621",
            r#"{"op":"set_favorite","id":12,"enabled":true}"#,
            auth
        )
        .await,
        json!({"ok": {}})
    );

    let reqs = main.requests();
    let pool_req = reqs
        .iter()
        .find(|r| r.target.starts_with("/pools.json"))
        .unwrap();
    assert!(
        !pool_req.target.contains("name_matches"),
        "blank pool filters must be omitted: {}",
        pool_req.target
    );
    let fav_req = reqs
        .iter()
        .find(|r| {
            r.method == "GET"
                && r.target.starts_with("/posts.json")
                && r.target.contains("fav%3AArtist")
        })
        .unwrap();
    assert!(
        fav_req.target.contains("rating%3As"),
        "safe e621 favorites query must retain the rating filter: {}",
        fav_req.target
    );
    let patch_req = reqs
        .iter()
        .find(|r| r.method == "PATCH" && r.target.starts_with("/users/17.json"))
        .unwrap();
    assert!(
        patch_req.body.contains("hide_comments") && patch_req.body.contains("true"),
        "expected hide_comments in PATCH body: {}",
        patch_req.body
    );

    // Null account avatar must serialize as {"ok": null}, not an error.
    let null_avatar_server =
        StubServer::start(|_| Reply::ok(sample_settings(17, "Artist", None))).await;
    let null_bridge = test_bridge(
        e621_client(&null_avatar_server.base_url),
        UNUSED_ORIGIN,
        Duration::ZERO,
    );
    assert_eq!(
        request(
            &null_bridge,
            19,
            "e621",
            r#"{"op":"account_avatar","safe_only":false}"#,
            auth
        )
        .await,
        json!({"ok": null})
    );

    // Anonymous identity returned from settings must be rejected as auth.
    let anon_server = StubServer::start(|_| Reply::ok(sample_settings(0, "Anonymous", None))).await;
    let anon_bridge = test_bridge(
        e621_client(&anon_server.base_url),
        UNUSED_ORIGIN,
        Duration::ZERO,
    );
    assert_eq!(
        request(&anon_bridge, 20, "e621", r#"{"op":"verify"}"#, auth).await,
        error("auth", Some(401), None)
    );
}

#[tokio::test]
async fn public_favorites_use_explicit_owner_and_optional_viewer_on_all_sites() {
    let e621 = StubServer::start(|_| Reply::ok(json!({"posts": [sample_e621_post(8, "s")]}))).await;
    let blep = StubServer::start(|_| Reply::ok(json!({"posts": [sample_blep_post(8, "s")]}))).await;
    let floofgens =
        StubServer::start(|_| Reply::ok(json!({"posts": [sample_floofgens_image(8, "s")]}))).await;
    let bridge = Bridge::with_clients(
        e621_client(&e621.base_url),
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, &blep.base_url).unwrap(),
        floofgens_client(&floofgens.base_url),
        Duration::ZERO,
    );
    for (n, site) in ["e621", "blep", "floofgens"].iter().enumerate() {
        for (i, auth) in [("", ""), ("viewer", "key")].into_iter().enumerate() {
            let result = request(
                &bridge,
                (n * 2 + i + 1) as i64,
                site,
                r#"{"op":"public_favorites","owner_id":77,"page":2,"limit":10}"#,
                auth,
            )
            .await;
            assert_eq!(result["ok"]["posts"][0]["id"], 8, "{site}: {result}");
            assert_eq!(result["ok"]["raw_count"], 1);
        }
        let invalid = request(
            &bridge,
            100 + n as i64,
            site,
            r#"{"op":"public_favorites","owner_id":0,"page":1,"limit":10}"#,
            ("", ""),
        )
        .await;
        assert_eq!(invalid, error("bad_request", None, None));
    }
    for server in [&e621, &blep, &floofgens] {
        let requests = server.requests();
        assert_eq!(requests.len(), 2);
        for request in &requests {
            assert!(request.target.starts_with("/favorites.json?"));
            assert!(request.target.contains("user_id=77"));
            assert!(request.target.contains("page=2"));
            assert!(!request.target.contains("tags="));
        }
        assert!(requests[0].authorization.is_none());
        assert!(requests[1].authorization.is_some());
    }
}

#[tokio::test]
async fn public_favorites_preserve_denial_and_owner_access() {
    let server = StubServer::start(|req| {
        if req.authorization.is_none() {
            Reply::status(403, vec![], "private")
        } else if req.target.contains("mode=extended") {
            Reply::ok(json!({"posts": [sample_floofgens_image(9, "s")]}))
        } else {
            Reply::ok(json!({"posts": [sample_blep_post(9, "s")]}))
        }
    })
    .await;
    let e621 = StubServer::start(|req| {
        if req.authorization.is_none() {
            Reply::status(403, vec![], "private")
        } else {
            Reply::ok(json!({"posts": [sample_e621_post(9, "s")]}))
        }
    })
    .await;
    let bridge = Bridge::with_clients(
        e621_client(&e621.base_url),
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, &server.base_url).unwrap(),
        floofgens_client(&server.base_url),
        Duration::ZERO,
    );
    for (index, site) in ["e621", "blep", "floofgens"].iter().enumerate() {
        let op = r#"{"op":"public_favorites","owner_id":77,"page":1,"limit":10}"#;
        assert_eq!(
            request(&bridge, (index * 2 + 1) as i64, site, op, ("", "")).await,
            error("denied", Some(403), None)
        );
        let result = request(&bridge, (index * 2 + 2) as i64, site, op, ("owner", "key")).await;
        assert_eq!(result["ok"]["posts"][0]["id"], 9);
    }
}

#[tokio::test]
async fn numeric_profile_uploads_use_search_on_all_sites() {
    let server = StubServer::start(|req| {
        if req.target.contains("mode=extended") {
            Reply::ok(json!({"posts": [sample_floofgens_image(8, "s")]}))
        } else {
            Reply::ok(json!({"posts": [sample_blep_post(8, "s")]}))
        }
    })
    .await;
    let e621 = StubServer::start(|_| Reply::ok(json!({"posts": [sample_e621_post(8, "s")]}))).await;
    let bridge = Bridge::with_clients(
        e621_client(&e621.base_url),
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, &server.base_url).unwrap(),
        floofgens_client(&server.base_url),
        Duration::ZERO,
    );
    for (n, site) in ["e621", "blep", "floofgens"].iter().enumerate() {
        let result = request(
            &bridge,
            n as i64 + 1,
            site,
            r#"{"op":"search","tags":"user_id:17 order:id_desc rating:s","page":2,"limit":10}"#,
            ("", ""),
        )
        .await;
        assert_eq!(result["ok"][0]["id"], 8, "{site}: {result}");
    }
    for request in e621.requests().into_iter().chain(server.requests()) {
        let target = request.target.to_ascii_lowercase();
        assert!(target.contains("user_id%3a17"));
        assert!(target.contains("order%3aid_desc"));
        assert!(target.contains("rating%3as"));
        assert!(target.contains("page=2"));
        assert!(request.authorization.is_none());
    }
}

#[tokio::test]
async fn blep_adapter_filters_safe_popular_and_flattens_posts() {
    let blep = StubServer::start(|req| {
        if req.target.starts_with("/posts.json") {
            Reply::ok(json!({"posts": [sample_blep_post(55, "q")]}))
        } else if req.target.starts_with("/popular.json") {
            Reply::ok(json!({"posts": [sample_blep_post(1, "s"), sample_blep_post(2, "q"), sample_blep_post(3, "e")]}))
        } else if req.target.starts_with("/favorites.json") && req.method == "GET" {
            Reply::ok(json!({"posts": [sample_blep_post(7, "e")]}))
        } else if req.target.starts_with("/favorites.json") && req.method == "POST" {
            Reply::ok(json!({}))
        } else if req.target.starts_with("/users/me.json") {
            Reply::ok(sample_settings(9, "BlepUser", None))
        } else if req.target.starts_with("/tags.json") {
            Reply::ok(json!([{"id": 1, "name": "fox", "category": 0, "post_count": 42}]))
        } else {
            Reply::status(404, Vec::new(), "not found")
        }
    }).await;

    let bridge = test_bridge(e621_client(UNUSED_ORIGIN), &blep.base_url, Duration::ZERO);
    let auth = ("BlepUser", "key");

    let searched = request(
        &bridge,
        1,
        "blep",
        r#"{"op":"search","tags":"sky","page":1,"limit":10}"#,
        auth,
    )
    .await;
    let post = &searched["ok"][0];
    assert_eq!(post["preview"], "https://blep.example/55_prev.jpg");
    assert_eq!(post["video"], "https://blep.example/55.mp4");
    assert_eq!(
        post["tag_groups"],
        json!([["general", 1], ["artist", 1], ["copyright", 1]])
    );
    assert_eq!(post["tags"], json!(["sky", "painter", "demo"]));
    let sources = post["video_sources"].as_array().unwrap();
    assert_eq!(sources[0]["kind"], "original");
    assert_eq!(sources[1]["kind"], "mp4");
    assert_eq!(sources[2]["kind"], "720p");
    assert_eq!(sources[3]["kind"], "480p");

    let popular_safe = request(
        &bridge,
        2,
        "blep",
        r#"{"op":"popular","scale":"week","date":"2026-12-22","safe_only":true}"#,
        ("", ""),
    )
    .await;
    assert_eq!(popular_safe["ok"].as_array().unwrap().len(), 1);
    assert_eq!(popular_safe["ok"][0]["id"], 1);

    // Blep favorites return the site's page as-is even when safe_only is true.
    let favs = request(
        &bridge,
        3,
        "blep",
        r#"{"op":"favorites","page":1,"limit":10,"safe_only":true}"#,
        auth,
    )
    .await;
    assert_eq!(favs["ok"]["posts"][0]["rating"], "e");
    assert_eq!(
        request(&bridge, 4, "blep", r#"{"op":"verify"}"#, auth).await,
        json!({"ok": {"id": 9, "name": "BlepUser"}})
    );
    assert_eq!(
        request(
            &bridge,
            5,
            "blep",
            r#"{"op":"set_favorite","id":7,"enabled":true}"#,
            auth
        )
        .await,
        json!({"ok": {}})
    );
    assert_eq!(
        request(
            &bridge,
            6,
            "blep",
            r#"{"op":"suggestions","prefix":"fo"}"#,
            ("", "")
        )
        .await,
        json!({"ok": ["fox"]})
    );
}

#[tokio::test]
async fn maps_http_statuses_and_invalid_json_to_canonical_codes() {
    let cases = [
        (400, "bad_request"),
        (401, "auth"),
        (403, "denied"),
        (404, "not_found"),
        (410, "page_limit"),
        (412, "bad_request"),
        (422, "bad_request"),
        (429, "limited"),
        (500, "network"),
        (503, "limited"),
    ];
    let mut replies: Vec<Reply> = cases
        .iter()
        .map(|(status, _)| Reply::status(*status, Vec::new(), "err"))
        .collect();
    replies.push(Reply::status(200, Vec::new(), "{not-json"));
    let server = StubServer::queued(replies).await;

    let bridge = test_bridge(e621_client(&server.base_url), UNUSED_ORIGIN, Duration::ZERO);
    for (idx, (status, code)) in cases.iter().enumerate() {
        assert_eq!(
            request(
                &bridge,
                idx as i64 + 1,
                "e621",
                r#"{"op":"post","id":1}"#,
                ("", "")
            )
            .await,
            error(code, Some(*status), None),
            "status {status}"
        );
    }
    assert_eq!(
        request(&bridge, 100, "e621", r#"{"op":"post","id":1}"#, ("", "")).await,
        error("decode", None, None)
    );
}

#[tokio::test]
async fn paces_each_http_hop_and_groups_alias_while_isolating_blep() {
    let spacing = Duration::from_millis(120);
    let main = StubServer::start(|req| {
        if req.target.starts_with("/users.json") {
            Reply::ok(json!([{"id": 1, "avatar_id": 10}]))
        } else {
            Reply::ok(json!({"posts": [sample_e621_post(10, "s")]}))
        }
    })
    .await;
    let safe =
        StubServer::start(|_| Reply::ok(json!({"posts": [sample_e621_post(20, "s")]}))).await;
    let blep =
        StubServer::start(|_| Reply::ok(json!({"posts": [sample_blep_post(30, "s")]}))).await;
    let bridge = Arc::new(test_bridge(
        e621_client_with_safe(&main.base_url, &safe.base_url),
        &blep.base_url,
        spacing,
    ));

    // Multi-hop pacing: avatar_previews performs 2 HTTP hops (/users.json then /posts.json).
    let res = request(
        &bridge,
        1,
        "e621",
        r#"{"op":"avatar_previews","ids":[1],"safe_only":true}"#,
        ("", ""),
    )
    .await;
    assert_eq!(res, json!({"ok": {"1": "https://cdn.example/10_prev.jpg"}}));
    let hops = main.requests();
    assert_eq!(hops.len(), 2);
    assert!(
        hops[1].at.duration_since(hops[0].at) >= spacing - Duration::from_millis(20),
        "expected per-hop pacing >= {spacing:?}, got {:?}",
        hops[1].at.duration_since(hops[0].at)
    );

    // Clear spacing window before testing alias grouping vs independent Blep origin.
    sleep(spacing + Duration::from_millis(20)).await;
    let b1 = Arc::clone(&bridge);
    let b2 = Arc::clone(&bridge);
    let b3 = Arc::clone(&bridge);
    let (r_main, r_safe, r_blep) = tokio::join!(
        async move {
            request(
                &b1,
                2,
                "e621",
                r#"{"op":"search","tags":"a","page":1,"limit":1}"#,
                ("", ""),
            )
            .await
        },
        async move {
            request(
                &b2,
                3,
                "e621",
                r#"{"op":"popular","scale":"day","date":"2026-12-22","safe_only":true}"#,
                ("", ""),
            )
            .await
        },
        async move {
            request(
                &b3,
                4,
                "blep",
                r#"{"op":"search","tags":"b","page":1,"limit":1}"#,
                ("", ""),
            )
            .await
        },
    );
    assert!(r_main.get("ok").is_some());
    assert!(r_safe.get("ok").is_some());
    assert!(r_blep.get("ok").is_some());

    let main_hit = main.requests().last().unwrap().at;
    let safe_hit = safe.requests()[0].at;
    let blep_hit = blep.requests()[0].at;
    let alias_gap = if safe_hit >= main_hit {
        safe_hit.duration_since(main_hit)
    } else {
        main_hit.duration_since(safe_hit)
    };
    let blep_gap = blep_hit.duration_since(main_hit.min(safe_hit));
    assert!(
        alias_gap >= spacing - Duration::from_millis(20),
        "e621 and safe_origin must share alias bucket, gap={alias_gap:?}"
    );
    assert!(
        blep_gap < spacing - Duration::from_millis(20),
        "blep must use independent origin bucket, gap={blep_gap:?}"
    );
}

#[tokio::test]
async fn retry_after_preserves_raw_ms_applies_cooldown_and_never_retries() {
    let http_date = fmt_http_date(SystemTime::now() + Duration::from_secs(2));
    let server = StubServer::queued(vec![Reply::status(
        429,
        vec![("Retry-After", "120".into())],
        "slow down",
    )])
    .await;
    let blep_server = StubServer::queued(vec![
        Reply::status(503, vec![("Retry-After", http_date)], "busy"),
        Reply::ok(json!({"posts": []})),
    ])
    .await;
    let bridge = test_bridge(
        e621_client(&server.base_url),
        &blep_server.base_url,
        Duration::from_millis(50),
    );

    // 429 on non-idempotent create_comment: zero auto-retry, raw retry_after_ms=120000 preserved.
    let err = request(
        &bridge,
        1,
        "e621",
        r#"{"op":"create_comment","post_id":12,"body":"once"}"#,
        ("u", "k"),
    )
    .await;
    assert_eq!(err, error("limited", Some(429), Some(120_000)));
    assert_eq!(server.requests().len(), 1);

    // 503 with HTTP-date on Blep: zero auto-retry, retry_after_ms populated, next request waits for cooldown.
    let err = request(
        &bridge,
        2,
        "blep",
        r#"{"op":"search","tags":"x","page":1,"limit":1}"#,
        ("", ""),
    )
    .await;
    assert_eq!(err["err"]["code"], "limited");
    assert_eq!(err["err"]["http_status"], 503);
    let delay_ms = err["err"]["retry_after_ms"].as_u64().unwrap();
    assert!(
        delay_ms > 0 && delay_ms <= 3_000,
        "unexpected HTTP-date retry_after_ms={delay_ms}"
    );
    assert_eq!(blep_server.requests().len(), 1);

    let ok = request(
        &bridge,
        3,
        "blep",
        r#"{"op":"search","tags":"x","page":1,"limit":1}"#,
        ("", ""),
    )
    .await;
    assert_eq!(ok, json!({"ok": []}));
    let reqs = blep_server.requests();
    assert_eq!(reqs.len(), 2);
    let waited = reqs[1].at.duration_since(reqs[0].at);
    assert!(
        waited >= Duration::from_millis(delay_ms.saturating_sub(200)),
        "expected cooldown wait ~{delay_ms}ms, got {waited:?}"
    );
}

#[tokio::test(start_paused = true)]
async fn retry_after_holds_the_next_request_for_the_full_deadline() {
    let buckets = Arc::new(Buckets::new(Duration::from_secs(1)));
    let limiter = SiteLimiter::new(buckets, Some("e621"));
    let origin = "https://e621.net";
    let token = CancellationToken::new();

    REQUEST_CANCEL
        .scope(token.clone(), async {
            e621_api::AsyncRateLimiter::acquire(&limiter, origin).await;
            e621_api::AsyncRateLimiter::on_retry_after(&limiter, origin, Duration::from_secs(120));
            let before = Instant::now();
            e621_api::AsyncRateLimiter::acquire(&limiter, origin).await;
            assert_eq!(before.elapsed(), Duration::from_secs(120));
        })
        .await;
}

#[tokio::test]
async fn cancel_while_waiting_consumes_zero_quota() {
    let spacing = Duration::from_millis(250);
    let server = StubServer::start(|req| {
        Reply::ok(json!({"posts": [sample_e621_post(if req.target.contains("tags=r1") { 1 } else if req.target.contains("tags=r2") { 2 } else { 3 }, "s")]}))
    }).await;

    let bridge = Arc::new(test_bridge(
        e621_client(&server.base_url),
        UNUSED_ORIGIN,
        spacing,
    ));

    let r1 = request(
        &bridge,
        1,
        "e621",
        r#"{"op":"search","tags":"r1","page":1,"limit":1}"#,
        ("", ""),
    )
    .await;
    assert_eq!(r1["ok"][0]["id"], 1);

    let b2 = Arc::clone(&bridge);
    let task2 = tokio::spawn(async move {
        request(
            &b2,
            2,
            "e621",
            r#"{"op":"search","tags":"r2","page":1,"limit":1}"#,
            ("", ""),
        )
        .await
    });
    sleep(Duration::from_millis(40)).await;
    bridge.cancel(2);
    bridge.cancel(2);
    let r2 = task2.await.unwrap();
    assert_eq!(r2, error("cancelled", None, None));

    let r3 = request(
        &bridge,
        3,
        "e621",
        r#"{"op":"search","tags":"r3","page":1,"limit":1}"#,
        ("", ""),
    )
    .await;
    assert_eq!(r3["ok"][0]["id"], 3);

    let reqs = server.requests();
    assert_eq!(reqs.len(), 2, "cancelled waiter must never hit the server");
    let gap = reqs[1].at.duration_since(reqs[0].at);
    assert!(
        gap < spacing + Duration::from_millis(180),
        "cancelled waiter consumed quota: gap={gap:?}"
    );
}

#[tokio::test]
async fn early_duplicate_and_active_id_races_are_safe() {
    let seen = Arc::new(Notify::new());
    let seen_clone = Arc::clone(&seen);
    let server = StubServer::start(move |_| Reply::StallHeaders {
        seen: Arc::clone(&seen_clone),
    })
    .await;

    let bridge = Arc::new(test_bridge(
        e621_client(&server.base_url),
        UNUSED_ORIGIN,
        Duration::ZERO,
    ));

    // Early cancel (and duplicate) before execute starts.
    bridge.cancel(900);
    bridge.cancel(900);
    assert_eq!(
        request(&bridge, 900, "e621", r#"{"op":"post","id":1}"#, ("", "")).await,
        error("cancelled", None, None)
    );
    assert_eq!(server.requests().len(), 0);

    // Duplicate ID while active returns bad_request without disrupting active call.
    let b1 = Arc::clone(&bridge);
    let active = tokio::spawn(async move {
        request(&b1, 901, "e621", r#"{"op":"post","id":1}"#, ("", "")).await
    });
    seen.notified().await;
    assert_eq!(
        request(&bridge, 901, "e621", r#"{"op":"post","id":1}"#, ("", "")).await,
        error("bad_request", None, None)
    );
    bridge.cancel(901);
    assert_eq!(active.await.unwrap(), error("cancelled", None, None));
}

#[tokio::test]
async fn cancel_in_flight_aborts_stalled_headers_and_body_immediately() {
    let header_seen = Arc::new(Notify::new());
    let header_seen_clone = Arc::clone(&header_seen);
    let body_seen = Arc::new(Notify::new());
    let body_seen_clone = Arc::clone(&body_seen);

    let header_server = StubServer::start(move |_| Reply::StallHeaders {
        seen: Arc::clone(&header_seen_clone),
    })
    .await;
    let body_server = StubServer::start(move |_| Reply::StallBody {
        seen: Arc::clone(&body_seen_clone),
        prefix: "{\"posts\":[".into(),
    })
    .await;
    let bridge = Arc::new(test_bridge(
        e621_client(&header_server.base_url),
        &body_server.base_url,
        Duration::ZERO,
    ));

    let b1 = Arc::clone(&bridge);
    let t1 =
        tokio::spawn(
            async move { request(&b1, 10, "e621", r#"{"op":"post","id":1}"#, ("", "")).await },
        );
    timeout(Duration::from_secs(2), header_seen.notified())
        .await
        .unwrap();
    let start = Instant::now();
    bridge.cancel(10);
    assert_eq!(
        timeout(Duration::from_millis(500), t1)
            .await
            .unwrap()
            .unwrap(),
        error("cancelled", None, None)
    );
    assert!(start.elapsed() < Duration::from_millis(500));

    let b2 = Arc::clone(&bridge);
    let t2 = tokio::spawn(async move {
        request(
            &b2,
            11,
            "blep",
            r#"{"op":"search","tags":"slow","page":1,"limit":1}"#,
            ("", ""),
        )
        .await
    });
    timeout(Duration::from_secs(2), body_seen.notified())
        .await
        .unwrap();
    let start = Instant::now();
    bridge.cancel(11);
    assert_eq!(
        timeout(Duration::from_millis(500), t2)
            .await
            .unwrap()
            .unwrap(),
        error("cancelled", None, None)
    );
    assert!(start.elapsed() < Duration::from_millis(500));
}

fn floofgens_client(base_url: &str) -> floofgens_api::AsyncClient {
    floofgens_api::AsyncClient::with_test_base_url(crate::USER_AGENT, base_url).unwrap()
}

fn floofgens_bridge(base_url: &str, spacing: Duration) -> Bridge {
    Bridge::with_clients(
        e621_client(UNUSED_ORIGIN),
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, UNUSED_ORIGIN).unwrap(),
        floofgens_client(base_url),
        spacing,
    )
}

fn decoded(target: &str) -> String {
    target
        .replace("%5B", "[")
        .replace("%5D", "]")
        .replace("%2A", "*")
}

fn sample_floofgens_image(id: u64, rating: &str) -> Value {
    json!({
        "id": id,
        "created_at": "2026-01-01T00:00:00Z",
        "uploader_id": 3,
        "uploader_name": "floof_up",
        "files": {
            "meta": { "ext": "png", "size": 1200, "has_sample": true },
            "original": { "width": 900, "height": 700, "url": format!("https://floof.example/{id}.png") },
            "preview": { "width": 150, "height": 116, "jpg": format!("https://floof.example/{id}_prev.jpg"), "webp": "" },
            "sample": { "width": 850, "height": 661, "jpg": format!("https://floof.example/{id}_sample.jpg"), "webp": format!("https://floof.example/{id}_sample.webp") },
            "video": null
        },
        "stats": { "score": { "up": 5, "down": 1, "total": 4 }, "fav_count": 6, "is_favorited": true },
        "has": { "notes": true },
        "relationships": { "parent_id": 2, "children": [8] },
        "pools": [11],
        "rating": rating,
        "description": "floof desc",
        "tags": { "general": ["fluffy", ""], "artist": ["floof_artist"], "lore": ["canon"] }
    })
}

fn sample_floofgens_video(id: u64) -> Value {
    json!({
        "id": id,
        "created_at": "2026-01-01T00:00:00Z",
        "files": {
            "meta": { "ext": "webm", "size": 9001, "has_sample": true },
            "original": { "width": 1280, "height": 720, "url": format!("https://floof.example/{id}.webm") },
            "preview": { "jpg": format!("https://floof.example/{id}_prev.jpg"), "webp": format!("https://floof.example/{id}_prev.webp") },
            "sample": { "jpg": "", "webp": "" },
            "video": {
                "has": true,
                "original": { "url": format!("https://floof.example/{id}.webm"), "codec": "vp9", "size": 9001, "width": 1280, "height": 720 },
                "variants": { "mp4": { "url": format!("https://floof.example/{id}.mp4"), "codec": "h264", "size": 4500, "width": 1280, "height": 720 } },
                "samples": {
                    "480p": { "url": format!("https://floof.example/{id}_480p.mp4"), "codec": "h264", "size": 2000, "width": 854, "height": 480 },
                    "720p": { "url": format!("https://floof.example/{id}_720p.mp4"), "codec": "h264", "size": 3000 }
                }
            }
        },
        "stats": { "score": { "total": -2 }, "fav_count": 1 },
        "sources": ["https://artist.example/work/2", "https://gallery.example/2"],
        "rating": "q",
        "tags": {}
    })
}

#[tokio::test]
async fn floofgens_safe_favorites_preserve_full_hidden_page_count() {
    let server = StubServer::start(|_| {
        Reply::ok(json!({"posts": [sample_floofgens_image(5, "e"), sample_floofgens_video(6)]}))
    })
    .await;
    let bridge = floofgens_bridge(&server.base_url, Duration::ZERO);
    let page = request(
        &bridge,
        1,
        "floofgens",
        r#"{"op":"favorites","page":1,"limit":2,"safe_only":true}"#,
        ("u", "k"),
    )
    .await;
    assert_eq!(page["ok"], json!({"posts": [], "raw_count": 2}));
}

#[tokio::test]
async fn floofgens_adapter_routes_endpoints_maps_media_and_filters_safe() {
    let server = StubServer::start(|req| {
        let target = decoded(&req.target);
        if target.starts_with("/posts.json") {
            Reply::ok(json!({"posts": [sample_floofgens_image(1, "e"), sample_floofgens_video(2)]}))
        } else if target.starts_with("/popular.json") {
            Reply::ok(json!({"posts": [sample_floofgens_image(3, "s"), sample_floofgens_image(4, "q")]}))
        } else if target.starts_with("/favorites.json") {
            Reply::ok(json!({"posts": [sample_floofgens_image(5, "e"), sample_floofgens_image(6, "s")]}))
        } else if target.starts_with("/comments.json") {
            Reply::ok(json!([{ "id": 70, "post_id": 7, "creator_id": 1, "creator_name": "c", "created_at": "t", "score": 2, "body": "hi" }]))
        } else if target.starts_with("/tags.json") {
            Reply::ok(json!([{ "id": 1, "name": "fox", "category": 0, "post_count": 9 }]))
        } else if target.starts_with("/users/me.json") {
            Reply::ok(json!({"id": null, "name": "Anonymous"}))
        } else {
            Reply::status(500, Vec::new(), "unexpected")
        }
    })
    .await;
    let bridge = floofgens_bridge(&server.base_url, Duration::ZERO);

    let posts = request(
        &bridge,
        1,
        "floofgens",
        r#"{"op":"search","tags":"fox","page":1,"limit":2}"#,
        ("", ""),
    )
    .await;
    assert_eq!(
        posts["ok"][0],
        json!({
            "id": 1,
            "uploader_id": 3,
            "uploader_name": "floof_up",
            "preview": "https://floof.example/1_prev.jpg",
            "sample": "https://floof.example/1_sample.webp",
            "original": "https://floof.example/1.png",
            "video": "",
            "video_sources": [],
            "ext": "png",
            "width": 900,
            "height": 700,
            "score": 4,
            "vote": null,
            "favorites": 6,
            "rating": "e",
            "artists": ["floof_artist"],
            "tags": ["fluffy", "floof_artist", "canon"],
            "tag_groups": [["general", 1], ["artist", 1], ["lore", 1]],
            "description": "floof desc",
            "favorited": true,
            "pool_ids": [11],
            "parent_id": 2,
            "child_ids": [8],
            "has_notes": true
        })
    );
    let video = &posts["ok"][1];
    assert_eq!(video["preview"], "https://floof.example/2_prev.webp");
    assert_eq!(
        video["description"],
        "https://artist.example/work/2\nhttps://gallery.example/2"
    );
    assert_eq!(video["sample"], "");
    assert_eq!(video["video"], "https://floof.example/2.mp4");
    let kinds: Vec<_> = video["video_sources"]
        .as_array()
        .unwrap()
        .iter()
        .map(|source| (source["kind"].clone(), source["url"].clone()))
        .collect();
    assert_eq!(
        kinds,
        vec![
            (json!("original"), json!("https://floof.example/2.webm")),
            (json!("mp4"), json!("https://floof.example/2.mp4")),
            (json!("720p"), json!("https://floof.example/2_720p.mp4")),
            (json!("480p"), json!("https://floof.example/2_480p.mp4")),
        ]
    );
    assert_eq!(video["video_sources"][2]["width"], 0);
    assert_eq!(video["video_sources"][2]["height"], 720);
    assert_eq!(video["video_sources"][0]["codec"], "vp9");

    let popular = request(
        &bridge,
        2,
        "floofgens",
        r#"{"op":"popular","scale":"day","date":"2026-12-01","safe_only":true}"#,
        ("", ""),
    )
    .await;
    let ids: Vec<_> = popular["ok"]
        .as_array()
        .unwrap()
        .iter()
        .map(|p| p["id"].clone())
        .collect();
    assert_eq!(ids, vec![json!(3)]);

    let favorites = request(
        &bridge,
        3,
        "floofgens",
        r#"{"op":"favorites","page":1,"limit":5,"safe_only":true}"#,
        ("u", "k"),
    )
    .await;
    assert_eq!(favorites["ok"]["raw_count"], 2);
    let ids: Vec<_> = favorites["ok"]["posts"]
        .as_array()
        .unwrap()
        .iter()
        .map(|p| p["id"].clone())
        .collect();
    assert_eq!(ids, vec![json!(6)]);
    let unfiltered = request(
        &bridge,
        4,
        "floofgens",
        r#"{"op":"favorites","page":1,"limit":5,"safe_only":false}"#,
        ("u", "k"),
    )
    .await;
    assert_eq!(unfiltered["ok"]["posts"].as_array().unwrap().len(), 2);

    let comments = request(
        &bridge,
        5,
        "floofgens",
        r#"{"op":"comments","post_id":7,"page":2}"#,
        ("", ""),
    )
    .await;
    assert_eq!(comments["ok"][0]["id"], 70);
    assert_eq!(comments["ok"][0]["body"], "hi");

    let tags = request(
        &bridge,
        6,
        "floofgens",
        r#"{"op":"suggestions","prefix":"fo"}"#,
        ("", ""),
    )
    .await;
    assert_eq!(tags, json!({"ok": ["fox"]}));
    let artists = request(
        &bridge,
        7,
        "floofgens",
        r#"{"op":"artist_suggestions","prefix":"Fo"}"#,
        ("", ""),
    )
    .await;
    assert_eq!(artists, json!({"ok": ["fox"]}));

    let verify = request(&bridge, 8, "floofgens", r#"{"op":"verify"}"#, ("u", "k")).await;
    assert_eq!(verify["err"]["code"], "auth");

    let avatar = request(
        &bridge,
        9,
        "floofgens",
        r#"{"op":"account_avatar","safe_only":false}"#,
        ("u", "k"),
    )
    .await;
    assert_eq!(avatar, error("unsupported", None, None));
    let previews = request(
        &bridge,
        10,
        "floofgens",
        r#"{"op":"avatar_previews","ids":[1],"safe_only":false}"#,
        ("", ""),
    )
    .await;
    assert_eq!(previews, error("unsupported", None, None));

    let targets: Vec<_> = server
        .requests()
        .iter()
        .map(|r| decoded(&r.target))
        .collect();
    assert_eq!(
        targets.len(),
        8,
        "unsupported ops must not reach the network: {targets:?}"
    );
    assert!(targets[1].starts_with("/popular.json?") && targets[1].contains("safe_mode=true"));
    assert!(targets[1].contains("date=2026-12-01") && targets[1].contains("scale=day"));
    assert!(targets[2].starts_with("/favorites.json?"));
    assert!(server.requests()[2].authorization.is_some());
    let comments = &targets[4];
    assert!(comments.starts_with("/comments.json?"));
    for part in [
        "group_by=comment",
        "search[post_id]=7",
        "page=2",
        "limit=10",
    ] {
        assert!(comments.contains(part), "{comments} missing {part}");
    }
    for (target, prefix) in [(&targets[5], "fo"), (&targets[6], "fo")] {
        assert!(target.starts_with("/tags.json?"), "{target}");
        for part in [
            format!("search[name_matches]={prefix}*"),
            "search[order]=count".to_owned(),
            "search[hide_empty]=true".to_owned(),
            "limit=20".to_owned(),
        ] {
            assert!(target.contains(&part), "{target} missing {part}");
        }
    }
    assert!(!targets[5].contains("search[category]"));
    assert!(targets[6].contains("search[category]=1"));
    assert!(targets[7].starts_with("/users/me.json"));
}

#[tokio::test]
async fn floofgens_verify_rejects_zero_id_and_anonymous_names() {
    let server = StubServer::queued(vec![
        Reply::ok(json!({"id": 0, "name": "someone"})),
        Reply::ok(json!({"id": 5, "name": "ANONYMOUS"})),
        Reply::ok(json!({"id": 5, "name": "floof"})),
    ])
    .await;
    let bridge = floofgens_bridge(&server.base_url, Duration::ZERO);
    for id in 1..=2 {
        let err = request(&bridge, id, "floofgens", r#"{"op":"verify"}"#, ("u", "k")).await;
        assert_eq!(err["err"]["code"], "auth");
    }
    let ok = request(&bridge, 3, "floofgens", r#"{"op":"verify"}"#, ("u", "k")).await;
    assert_eq!(ok, json!({"ok": {"id": 5, "name": "floof"}}));
}

#[tokio::test]
async fn floofgens_maps_http_statuses_to_canonical_codes() {
    let cases: Vec<(u16, Vec<(&'static str, String)>, Value)> = vec![
        (401, Vec::new(), error("auth", Some(401), None)),
        (403, Vec::new(), error("denied", Some(403), None)),
        (404, Vec::new(), error("not_found", Some(404), None)),
        (410, Vec::new(), error("page_limit", Some(410), None)),
        (400, Vec::new(), error("bad_request", Some(400), None)),
        (412, Vec::new(), error("bad_request", Some(412), None)),
        (422, Vec::new(), error("bad_request", Some(422), None)),
        (
            503,
            vec![("Retry-After", "0".into())],
            error("limited", Some(503), Some(0)),
        ),
        (503, Vec::new(), error("limited", Some(503), None)),
        (
            429,
            vec![("Retry-After", "120".into())],
            error("limited", Some(429), Some(120_000)),
        ),
    ];
    let server = StubServer::queued(
        cases
            .iter()
            .map(|(status, headers, _)| Reply::status(*status, headers.clone(), "nope"))
            .collect(),
    )
    .await;
    let bridge = floofgens_bridge(&server.base_url, Duration::ZERO);
    for (index, (_, _, expected)) in cases.iter().enumerate() {
        let got = request(
            &bridge,
            index as i64 + 1,
            "floofgens",
            r#"{"op":"post","id":1}"#,
            ("", ""),
        )
        .await;
        assert_eq!(&got, expected, "case {index}");
    }
    assert_eq!(
        server.requests().len(),
        cases.len(),
        "429 must never be retried"
    );
}

#[tokio::test]
async fn floofgens_limiter_is_isolated_and_cancelled_waiters_consume_no_quota() {
    let spacing = Duration::from_millis(300);
    let floof = StubServer::start(|req| {
        let id = req
            .target
            .split("tags=r")
            .nth(1)
            .and_then(|rest| rest[..1].parse::<u64>().ok())
            .unwrap_or(9);
        Reply::ok(json!({"posts": [sample_floofgens_image(id, "s")]}))
    })
    .await;
    let e621 = StubServer::start(|_| Reply::ok(json!({"posts": [sample_e621_post(1, "s")]}))).await;
    let blep = StubServer::start(|_| Reply::ok(json!({"posts": []}))).await;
    let bridge = Arc::new(Bridge::with_clients(
        e621_api::AsyncClient::with_test_base_url(crate::USER_AGENT, &e621.base_url).unwrap(),
        blep_api::AsyncClient::with_test_base_url(crate::USER_AGENT, &blep.base_url).unwrap(),
        floofgens_client(&floof.base_url),
        spacing,
    ));
    let search = |tags: &str| format!(r#"{{"op":"search","tags":"{tags}","page":1,"limit":1}}"#);

    let r1 = request(&bridge, 1, "floofgens", &search("r1"), ("", "")).await;
    assert_eq!(r1["ok"][0]["id"], 1);

    // Other sites are not held behind the floofgens bucket.
    let started = Instant::now();
    let e = request(&bridge, 2, "e621", &search("x"), ("", "")).await;
    assert_eq!(e["ok"][0]["id"], 1);
    let b = request(&bridge, 3, "blep", &search("x"), ("", "")).await;
    assert_eq!(b, json!({"ok": []}));
    assert!(
        started.elapsed() < spacing,
        "e621/blep waited on floofgens: {:?}",
        started.elapsed()
    );

    // A queued floofgens request cancelled while waiting never reaches the server.
    let b2 = Arc::clone(&bridge);
    let queued =
        tokio::spawn(async move { request(&b2, 4, "floofgens", &search("r2"), ("", "")).await });
    sleep(Duration::from_millis(40)).await;
    bridge.cancel(4);
    assert_eq!(queued.await.unwrap(), error("cancelled", None, None));

    let r3 = request(&bridge, 5, "floofgens", &search("r3"), ("", "")).await;
    assert_eq!(r3["ok"][0]["id"], 3);

    let reqs = floof.requests();
    assert_eq!(reqs.len(), 2, "cancelled waiter must never hit the server");
    let gap = reqs[1].at.duration_since(reqs[0].at);
    assert!(
        gap >= spacing - Duration::from_millis(20),
        "floofgens spacing not applied: {gap:?}"
    );
    assert!(
        gap < spacing + Duration::from_millis(180),
        "cancelled waiter consumed quota: {gap:?}"
    );
}
