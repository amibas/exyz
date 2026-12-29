#![cfg(feature = "test-loopback")]

mod common;

use common::{Stub, AUTH, DEADLINE};
use floofgens_api::{
    AsyncClient, AsyncError, AsyncRateLimiter, ClientConfig, PoolCategory, PoolOrder, PoolQuery,
    PopularScale, PostPage, TagCategory, TagOrder, TagQuery, TAG_CATEGORIES,
};
use std::future::Future;
use std::pin::Pin;
use std::sync::Arc;
use std::time::{Duration, SystemTime};
use tokio::sync::{mpsc, Semaphore};
use tokio::time::timeout;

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

fn full_v2_video_post() -> String {
    serde_json::json!({
        "id": 201625,
        "created_at": "2026-12-20T01:02:03.456-05:00",
        "updated_at": "2026-12-21T04:05:06.789-05:00",
        "change_seq": 42,
        "files": {
            "meta": {
                "md5": "bc64c9d7d8619762cebc086f1e87eea9",
                "ext": "webm",
                "size": 8192000,
                "duration": 12.5,
                "has_sample": true
            },
            "original": {
                "width": 1920,
                "height": 1080,
                "url": "https://static1.floofgens.net/data/original/bc/64/file.webm"
            },
            "preview": {
                "width": 425,
                "height": 239,
                "jpg": "https://static1.floofgens.net/data/preview/bc/64/file.jpg",
                "webp": "https://static1.floofgens.net/data/preview/bc/64/file.webp"
            },
            "sample": {
                "width": 1280,
                "height": 720,
                "jpg": "https://static1.floofgens.net/data/sample/bc/64/file.jpg",
                "webp": "https://static1.floofgens.net/data/sample/bc/64/file.webp"
            },
            "video": {
                "has": true,
                "original": {
                    "fps": 60.0,
                    "codec": "vp9",
                    "size": 8192000,
                    "width": 1920,
                    "height": 1080,
                    "url": "https://static1.floofgens.net/data/original/bc/64/file.webm"
                },
                "variants": {
                    "mp4": {
                        "fps": 60.0,
                        "codec": "avc1.4D401E",
                        "size": 7500000,
                        "width": 1964,
                        "height": 1080,
                        "url": "https://static1.floofgens.net/data/sample/bc/64/file_alt.mp4"
                    }
                },
                "samples": {
                    "480p": {
                        "fps": 60.0,
                        "codec": "vp9",
                        "size": 1200000,
                        "width": 854,
                        "height": 480,
                        "url": "https://static1.floofgens.net/data/sample/bc/64/file_480p.webm"
                    },
                    "720p": {
                        "fps": 60.0,
                        "codec": "vp9",
                        "size": 2600000,
                        "width": 1280,
                        "height": 720,
                        "url": "https://static1.floofgens.net/data/sample/bc/64/file_720p.webm"
                    }
                }
            }
        },
        "uploader_id": 63,
        "uploader_name": "kbi",
        "approver_id": 7,
        "stats": {
            "score": { "up": 40, "down": 2, "total": 38 },
            "fav_count": 15,
            "is_favorited": true,
            "vote": 1,
            "comment_count": 4,
            "hotness": 12.25
        },
        "flags": {
            "pending": false,
            "flagged": false,
            "note_locked": false,
            "status_locked": true,
            "rating_locked": false,
            "deleted": false
        },
        "has": {
            "parent": true,
            "children": true,
            "active_children": true,
            "notes": true,
            "sample": true
        },
        "relationships": {
            "parent_id": 201600,
            "children": [201630, 201631]
        },
        "pools": [732, 900],
        "rating": "e",
        "locked_tags": ["lore:test"],
        "sources": ["https://fixture.example/one", "https://fixture.example/two"],
        "description": "Fixture description",
        "tags": {
            "general": ["one", "two"],
            "artist": ["kbi"],
            "contributor": ["helper"],
            "copyright": ["franchise"],
            "character": ["protagonist"],
            "species": ["canine"],
            "invalid": [],
            "meta": ["highres"],
            "lore": ["floof"]
        }
    })
    .to_string()
}

fn deleted_post_with_null_media() -> String {
    serde_json::json!({
        "id": 201700,
        "created_at": "2026-12-22T00:00:00Z",
        "updated_at": null,
        "change_seq": null,
        "files": {
            "meta": {
                "md5": "00000000000000000000000000000000",
                "ext": "",
                "size": 0,
                "duration": null,
                "has_sample": false
            },
            "original": {
                "width": 0,
                "height": 0,
                "url": null
            },
            "preview": {
                "width": 0,
                "height": 0,
                "jpg": null,
                "webp": null
            },
            "sample": {
                "width": 0,
                "height": 0,
                "jpg": null,
                "webp": null
            }
        },
        "uploader_id": null,
        "uploader_name": null,
        "approver_id": null,
        "stats": {
            "score": { "up": 0, "down": 0, "total": 0 },
            "fav_count": 0,
            "is_favorited": false,
            "vote": 0,
            "comment_count": 0,
            "hotness": null
        },
        "flags": {
            "pending": false,
            "flagged": false,
            "note_locked": false,
            "status_locked": false,
            "rating_locked": false,
            "deleted": true
        },
        "has": {
            "parent": false,
            "children": false,
            "active_children": false,
            "notes": false,
            "sample": false
        },
        "relationships": {
            "parent_id": null,
            "children": []
        },
        "pools": [],
        "rating": "s",
        "locked_tags": [],
        "sources": [],
        "description": null,
        "tags": {
            "general": [],
            "artist": [],
            "contributor": [],
            "copyright": [],
            "character": [],
            "species": [],
            "invalid": [],
            "meta": [],
            "lore": []
        }
    })
    .to_string()
}

#[tokio::test]
async fn popular_calls_canonical_endpoint_with_safe_mode_and_extended_mode() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let body = format!("[{}]", deleted_post_with_null_media());

    let (request, result) = tokio::join!(
        stub.respond(200, &[], &body),
        timeout(
            DEADLINE,
            client.popular("2026-12-25", PopularScale::Day, true, Some(AUTH)),
        ),
    );
    assert_eq!(request.path(), "/popular.json");
    let query = request.query().unwrap();
    assert!(query.contains("date=2026-12-25"), "{query}");
    assert!(query.contains("scale=day"), "{query}");
    assert!(query.contains("mode=extended"), "{query}");
    assert!(query.contains("safe_mode=true"), "{query}");
    assert!(!query.contains("tags="), "{query}");
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    assert_eq!(result.unwrap().unwrap()[0].id, 201700);

    for (scale, token) in [
        (PopularScale::Week, "scale=week"),
        (PopularScale::Month, "scale=month"),
    ] {
        let (request, result) = tokio::join!(
            stub.respond(200, &[], "[]"),
            timeout(DEADLINE, client.popular("2026-12-25", scale, false, None)),
        );
        let query = request.query().unwrap();
        assert!(query.contains(token), "{query}");
        assert!(query.contains("mode=extended"), "{query}");
        assert!(!query.contains("safe_mode="), "{query}");
        assert!(!request.has_header_name("authorization"));
        assert!(result.unwrap().unwrap().is_empty());
    }

    let (request, result) = tokio::join!(
        stub.respond(200, &[], r#"{"posts": []}"#),
        timeout(
            DEADLINE,
            client.popular("2026-12-25", PopularScale::Day, false, None)
        ),
    );
    assert_eq!(request.path(), "/popular.json");
    assert!(result.unwrap().unwrap().is_empty());
}

#[tokio::test]
async fn comments_use_grouped_endpoint_not_html_post_comments() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let comment_json = serde_json::json!({
        "id": 9001,
        "created_at": "2026-12-20T01:02:03Z",
        "updated_at": "2026-12-20T02:03:04Z",
        "post_id": 201590,
        "creator_id": 63,
        "body": "structured body",
        "score": 4,
        "updater_id": null,
        "do_not_bump_post": false,
        "is_hidden": false,
        "is_sticky": true,
        "warning_type": null,
        "warning_user_id": null,
        "creator_name": "kbi",
        "updater_name": null,
        "vote": 1
    })
    .to_string();
    let body = format!("[{}]", comment_json);
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &body),
        timeout(DEADLINE, client.comments(201590, 2, 500, Some(AUTH))),
    );
    assert_eq!(request.path(), "/comments.json");
    let q = request.query().unwrap();
    assert!(q.contains("group_by=comment"), "{q}");
    assert!(q.contains("search%5Bpost_id%5D=201590"), "{q}");
    assert!(q.contains("page=2"), "{q}");
    assert!(q.contains("limit=100"), "{q}");
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    let comments = result.unwrap().unwrap();
    assert_eq!(comments.len(), 1);
    let c = &comments[0];
    assert_eq!(c.id, 9001);
    assert_eq!(c.post_id, 201590);
    assert_eq!(c.creator_id, 63);
    assert_eq!(c.creator_name, "kbi");
    assert_eq!(c.body.as_deref(), Some("structured body"));
    assert_eq!(c.score, 4);
    assert!(c.is_sticky);
    assert!(!c.is_hidden);
    assert_eq!(c.vote, Some(1));
    assert_eq!(c.updater_id, None);
    assert_eq!(c.updater_name, None);
    assert_eq!(c.warning_type, None);

    // Enveloped and empty-array responses, plus 10-item default limit is not forced.
    let enveloped = format!(r#"{{"comments": [{}]}}"#, comment_json);
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &enveloped),
        timeout(DEADLINE, client.comments(201590, 0, 10, None)),
    );
    assert!(request.query().unwrap().contains("page=1"));
    assert!(request.query().unwrap().contains("limit=10"));
    assert_eq!(result.unwrap().unwrap()[0].id, 9001);

    assert!(matches!(
        client.comments(0, 1, 10, None).await,
        Err(AsyncError::Invalid)
    ));
}

#[tokio::test]
async fn update_comment_rejects_negative_acknowledgement() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let (request, result) = tokio::join!(
        stub.respond(200, &[], r#"{"success":false}"#),
        timeout(DEADLINE, client.update_comment(9002, "  new text  ", AUTH)),
    );
    assert_eq!(request.request_line(), "PATCH /comments/9002.json HTTP/1.1");
    assert_eq!(request.body(), "comment%5Bbody%5D=new+text");
    assert!(matches!(result.unwrap(), Err(AsyncError::Rejected)));
    for (id, body) in [(0, "text"), (1, " \n")] {
        assert!(matches!(
            client.update_comment(id, body, AUTH).await,
            Err(AsyncError::Invalid)
        ));
    }
}

#[tokio::test]
async fn create_comment_posts_form_and_decodes_created_comment() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let comment_json = r#"{
        "id": 9002,
        "post_id": 201590,
        "creator_id": 63,
        "creator_name": "kbi",
        "created_at": "2026-12-21T00:00:00Z",
        "score": 0,
        "is_hidden": false,
        "body": "hello world"
    }"#;
    let (request, result) = tokio::join!(
        stub.respond(201, &[], comment_json),
        timeout(
            DEADLINE,
            client.create_comment(201590, "  hello world  ", AUTH)
        ),
    );
    assert_eq!(request.request_line(), "POST /comments.json HTTP/1.1");
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    assert!(request.has_header("content-type: application/x-www-form-urlencoded"));
    let form = request.body();
    assert!(form.contains("comment%5Bpost_id%5D=201590"), "{form}");
    assert!(form.contains("comment%5Bbody%5D=hello+world"), "{form}");
    let comment = result.unwrap().unwrap();
    assert_eq!(comment.id, 9002);
    assert_eq!(comment.post_id, 201590);
    assert_eq!(comment.body.as_deref(), Some("hello world"));

    // Enveloped comment response is accepted too.
    let enveloped = format!(r#"{{"comment": {}}}"#, comment_json);
    let (_, result) = tokio::join!(
        stub.respond(200, &[], &enveloped),
        timeout(DEADLINE, client.create_comment(201590, "hello world", AUTH)),
    );
    assert_eq!(result.unwrap().unwrap().id, 9002);

    // Rejected responses surface as Rejected.
    let (_, result) = tokio::join!(
        stub.respond(200, &[], r#"{"success": false, "message": "nope"}"#),
        timeout(DEADLINE, client.create_comment(201590, "hello world", AUTH)),
    );
    assert!(matches!(result.unwrap(), Err(AsyncError::Rejected)));

    // Mismatched post_id or zero id is rejected.
    for body in [
        r#"{"id": 9002, "post_id": 1, "creator_id": 63}"#,
        r#"{"id": 0, "post_id": 201590, "creator_id": 63}"#,
    ] {
        let (_, result) = tokio::join!(
            stub.respond(200, &[], body),
            timeout(DEADLINE, client.create_comment(201590, "hello", AUTH)),
        );
        assert!(matches!(result.unwrap(), Err(AsyncError::Rejected)));
    }

    let empty_auth = floofgens_api::Auth {
        username: "reader",
        api_key: " ",
    };
    for (post_id, body, auth) in [(0, "ok", AUTH), (1, "   ", AUTH), (1, "ok", empty_auth)] {
        assert!(matches!(
            client.create_comment(post_id, body, auth).await,
            Err(AsyncError::Invalid)
        ));
    }
}

#[tokio::test]
async fn verify_accepts_canonical_identity_and_rejects_anonymous_forms() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let (request, result) = tokio::join!(
        stub.respond(200, &[], r#"{"id": 63, "name": "kbi"}"#),
        timeout(DEADLINE, client.verify(AUTH)),
    );
    assert_eq!(request.path(), "/users/me.json");
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    let identity = result.unwrap().unwrap();
    assert_eq!(identity.id, 63);
    assert_eq!(identity.name, "kbi");

    for body in [
        r#"{"id": null, "name": "Anonymous"}"#,
        r#"{"id": 0, "name": "someone"}"#,
        r#"{"id": 63, "name": "Anonymous"}"#,
        r#"{"id": 63, "name": " anonymous "}"#,
        r#"{"id": 63, "name": "   "}"#,
        r#"{"name": "kbi"}"#,
    ] {
        let (_, result) = tokio::join!(
            stub.respond(200, &[], body),
            timeout(DEADLINE, client.verify(AUTH)),
        );
        assert!(
            matches!(result.unwrap(), Err(AsyncError::AuthenticationFailed)),
            "accepted verify body {body}"
        );
    }

    let (_, result) = tokio::join!(
        stub.respond(200, &[], "not json"),
        timeout(DEADLINE, client.verify(AUTH)),
    );
    assert!(matches!(result.unwrap(), Err(AsyncError::Decode(_))));

    let empty_auth = floofgens_api::Auth {
        username: "reader",
        api_key: " ",
    };
    assert!(matches!(
        client.verify(empty_auth).await,
        Err(AsyncError::Invalid)
    ));
}

#[tokio::test]
async fn settings_decode_whitelisted_fields_and_reject_anonymous() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let body = r#"{
        "id": 42,
        "name": " tester ",
        "avatar_id": 123,
        "profile_about": "about",
        "profile_artinfo": "art",
        "blacklisted_tags": "bad_tag",
        "blacklist_users": true,
        "enable_safe_mode": false,
        "comment_threshold": -5,
        "hide_comments": true,
        "description_collapsed_initially": true,
        "show_post_statistics": false,
        "email": "private@example.com",
        "api_key": "secret"
    }"#;
    let (request, result) = tokio::join!(
        stub.respond(200, &[], body),
        timeout(DEADLINE, client.settings(AUTH)),
    );
    assert_eq!(request.path(), "/users/me.json");
    let settings = result.unwrap().unwrap();
    assert_eq!(settings.id, 42);
    assert_eq!(settings.name, "tester");
    assert_eq!(settings.avatar_id, Some(123));
    assert_eq!(settings.profile_about, "about");
    assert_eq!(settings.profile_artinfo, "art");
    assert_eq!(settings.blacklisted_tags, "bad_tag");
    assert!(settings.blacklist_users);
    assert!(!settings.enable_safe_mode);
    assert_eq!(settings.comment_threshold, -5);
    assert!(settings.hide_comments);
    assert!(settings.description_collapsed_initially);
    assert!(!settings.show_post_statistics);

    // Minimal body uses safe defaults.
    let (_, result) = tokio::join!(
        stub.respond(200, &[], r#"{"id": 9, "name": "tester"}"#),
        timeout(DEADLINE, client.settings(AUTH)),
    );
    let minimal = result.unwrap().unwrap();
    assert_eq!(minimal.id, 9);
    assert_eq!(minimal.avatar_id, None);
    assert_eq!(minimal.profile_about, "");
    assert_eq!(minimal.profile_artinfo, "");
    assert_eq!(minimal.blacklisted_tags, "");
    assert!(!minimal.blacklist_users);
    assert!(minimal.enable_safe_mode);
    assert_eq!(minimal.comment_threshold, 0);
    assert!(!minimal.hide_comments);
    assert!(!minimal.description_collapsed_initially);
    assert!(!minimal.show_post_statistics);

    for bad in [
        r#"{"id": null, "name": "Anonymous"}"#,
        r#"{"id": 0, "name": "someone"}"#,
        r#"{"id": 7, "name": "Anonymous"}"#,
        r#"{"id": 7, "name": " anonymous "}"#,
        r#"{"name": "someone"}"#,
    ] {
        let (_, result) = tokio::join!(
            stub.respond(200, &[], bad),
            timeout(DEADLINE, client.settings(AUTH)),
        );
        assert!(
            matches!(result.unwrap(), Err(AsyncError::AuthenticationFailed)),
            "accepted settings body {bad}"
        );
    }
    let (_, result) = tokio::join!(
        stub.respond(200, &[], "not json"),
        timeout(DEADLINE, client.settings(AUTH)),
    );
    assert!(matches!(result.unwrap(), Err(AsyncError::Decode(_))));
}
#[tokio::test]
async fn update_settings_patches_only_whitelisted_fields_then_refetches() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let updated_body =
        r#"{"id": 42, "name": "renamed", "profile_about": "hello", "enable_safe_mode": true}"#;
    let changes = serde_json::json!({
        "id": 999,
        "name": "evil",
        "email": "evil@example.com",
        "is_admin": true,
        "avatar_id": 123,
        "profile_about": "hello",
        "profile_artinfo": "art",
        "blacklisted_tags": "bad_tag another",
        "blacklist_users": true,
        "enable_safe_mode": true,
        "comment_threshold": 3,
        "hide_comments": false,
        "description_collapsed_initially": true,
        "show_post_statistics": false
    });
    let update = tokio::spawn({
        let client = client.clone();
        async move { client.update_settings(42, &changes, AUTH).await }
    });
    let patch = stub.respond(204, &[], "").await;
    assert_eq!(patch.request_line(), "PATCH /users/42.json HTTP/1.1");
    assert!(patch.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    assert!(patch.has_header("content-type: application/x-www-form-urlencoded"));
    let form = patch.body();
    assert_eq!(
        form,
        "user%5Bprofile_about%5D=hello\
         &user%5Bprofile_artinfo%5D=art\
         &user%5Bblacklisted_tags%5D=bad_tag+another\
         &user%5Bblacklist_users%5D=true\
         &user%5Benable_safe_mode%5D=true\
         &user%5Bcomment_threshold%5D=3\
         &user%5Bhide_comments%5D=false\
         &user%5Bdescription_collapsed_initially%5D=true\
         &user%5Bshow_post_statistics%5D=false"
    );
    let (get, result) = tokio::join!(
        stub.respond(200, &[], updated_body),
        timeout(DEADLINE, update),
    );
    assert_eq!(get.path(), "/users/me.json");
    let settings = result.unwrap().unwrap().unwrap();
    assert_eq!(settings.id, 42);
    assert_eq!(settings.name, "renamed");
    assert_eq!(settings.profile_about, "hello");

    // Empty/unknown-only changes skip PATCH and refetch settings directly.
    let noop_changes = serde_json::json!({"id": 1, "unknown": true});
    let (get, result) = tokio::join!(
        stub.respond(200, &[], updated_body),
        timeout(DEADLINE, client.update_settings(42, &noop_changes, AUTH)),
    );
    assert_eq!(get.path(), "/users/me.json");
    assert_eq!(result.unwrap().unwrap().id, 42);

    // Avatar-only changes must never issue a PATCH, even for avatar removal.
    for avatar in [
        serde_json::Value::Null,
        serde_json::json!(0),
        serde_json::json!(123),
    ] {
        let changes = serde_json::json!({"avatar_id": avatar});
        let (request, result) = tokio::join!(
            stub.respond(200, &[], updated_body),
            timeout(DEADLINE, client.update_settings(42, &changes, AUTH)),
        );
        assert_eq!(request.request_line(), "GET /users/me.json HTTP/1.1");
        assert_eq!(result.unwrap().unwrap().id, 42);
    }

    // PATCH body success=false is rejected without refetching.
    let rejected_changes = serde_json::json!({"profile_about": "x"});
    let (_, result) = tokio::join!(
        stub.respond(200, &[], r#"{"success": false, "reason": "nope"}"#),
        timeout(
            DEADLINE,
            client.update_settings(42, &rejected_changes, AUTH)
        ),
    );
    assert!(matches!(result.unwrap(), Err(AsyncError::Rejected)));

    // Mismatched identity in refetched settings is rejected.
    let update = tokio::spawn({
        let client = client.clone();
        async move {
            client
                .update_settings(42, &serde_json::json!({"profile_about": "x"}), AUTH)
                .await
        }
    });
    let patch = stub.respond(204, &[], "").await;
    assert_eq!(patch.request_line(), "PATCH /users/42.json HTTP/1.1");
    let (_, result) = tokio::join!(
        stub.respond(200, &[], r#"{"id": 7, "name": "other"}"#),
        timeout(DEADLINE, update),
    );
    assert!(matches!(
        result.unwrap().unwrap(),
        Err(AsyncError::Rejected)
    ));

    // Validation before sending.
    let empty_auth = floofgens_api::Auth {
        username: "reader",
        api_key: " ",
    };
    assert!(matches!(
        client
            .update_settings(0, &serde_json::json!({}), AUTH)
            .await,
        Err(AsyncError::Invalid)
    ));
    assert!(matches!(
        client
            .update_settings(42, &serde_json::json!({}), empty_auth)
            .await,
        Err(AsyncError::Invalid)
    ));
    for changes in [
        serde_json::json!([]),
        serde_json::json!({"profile_about": null}),
        serde_json::json!({"comment_threshold": "3"}),
        serde_json::json!({"comment_threshold": 3_000_000_000_i64}),
        serde_json::json!({"blacklist_users": 1}),
    ] {
        assert!(matches!(
            client.update_settings(42, &changes, AUTH).await,
            Err(AsyncError::Invalid)
        ));
    }
}

#[tokio::test]
async fn hide_comment_accepts_enveloped_result_and_rejects_empty_body() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    assert!(matches!(
        client.hide_comment(0, AUTH).await,
        Err(AsyncError::Invalid)
    ));
    let (request, result) = tokio::join!(
        stub.respond(
            200,
            &[],
            r#"{"comment":{"id":12,"post_id":4,"is_hidden":true}}"#
        ),
        timeout(DEADLINE, client.hide_comment(12, AUTH)),
    );
    assert_eq!(
        request.request_line(),
        "POST /comments/12/hide.json HTTP/1.1"
    );
    assert!(request.body().is_empty());
    let row = result.unwrap().unwrap();
    assert_eq!(row.id, 12);
    assert!(row.is_hidden);
    let (_, result) = tokio::join!(
        stub.respond(204, &[], ""),
        timeout(DEADLINE, client.hide_comment(12, AUTH)),
    );
    assert!(matches!(result.unwrap(), Err(AsyncError::Decode(_))));
}

#[tokio::test]
async fn comment_vote_rejects_invalid_inputs_and_preserves_explicit_rejection() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    assert!(matches!(
        client.comment(0, None).await,
        Err(AsyncError::Invalid)
    ));
    assert!(matches!(
        client.vote_comment(12, 0, true, AUTH).await,
        Err(AsyncError::Invalid)
    ));
    assert!(matches!(
        client.delete_comment_vote(0, AUTH).await,
        Err(AsyncError::Invalid)
    ));
    let (request, result) = tokio::join!(
        stub.respond(200, &[], r#"{"success":false}"#),
        timeout(DEADLINE, client.delete_comment_vote(12, AUTH)),
    );
    assert_eq!(
        request.request_line(),
        "DELETE /comments/12/votes.json HTTP/1.1"
    );
    assert!(matches!(result.unwrap(), Err(AsyncError::Rejected)));
}

#[tokio::test]
async fn post_vote_rejects_invalid_directions_and_supports_bodyless_undo() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    assert!(matches!(
        client.vote(12, 0, true, AUTH).await,
        Err(AsyncError::Invalid)
    ));
    let (request, result) = tokio::join!(
        stub.respond(204, &[], ""),
        timeout(DEADLINE, client.delete_vote(12, AUTH)),
    );
    assert_eq!(
        request.request_line(),
        "DELETE /posts/12/votes.json HTTP/1.1"
    );
    result.unwrap().unwrap();
}

#[tokio::test]
async fn favorites_require_an_owner_or_authenticated_viewer() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    for owner in [Some(0), None] {
        assert!(matches!(
            client.favorites(owner, 1, 10, None).await,
            Err(AsyncError::Invalid)
        ));
    }
    let (request, result) = tokio::join!(
        stub.respond(200, &[], "[]"),
        timeout(DEADLINE, client.favorites(Some(77), 3, 10, None)),
    );
    assert_eq!(request.path(), "/favorites.json");
    let query = request.query().unwrap();
    assert!(query.contains("user_id=77") && query.contains("page=3"));
    assert!(query.contains("mode=extended"));
    assert!(result.unwrap().unwrap().is_empty());
}

#[tokio::test]
async fn favorites_requests_extended_posts_and_mutations_use_favorite_endpoints() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let post_json = full_v2_video_post();
    let body = format!("[{}]", post_json);

    let (request, result) = tokio::join!(
        stub.respond(200, &[], &body),
        timeout(DEADLINE, client.favorites(None, 2, 500, Some(AUTH))),
    );
    assert_eq!(request.path(), "/favorites.json");
    let q = request.query().unwrap();
    assert!(q.contains("page=2"), "{q}");
    assert!(q.contains("limit=320"), "{q}");
    assert!(q.contains("mode=extended"), "{q}");
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    let posts = result.unwrap().unwrap();
    assert_eq!(posts[0].id, 201625);

    // Enveloped "posts" and "favorites" lists both decode; page 0 becomes 1.
    for envelope in ["posts", "favorites"] {
        let body = format!(r#"{{"{envelope}": [{}]}}"#, post_json);
        let (request, result) = tokio::join!(
            stub.respond(200, &[], &body),
            timeout(DEADLINE, client.favorites(None, 0, 10, Some(AUTH))),
        );
        assert!(request.query().unwrap().contains("page=1"));
        assert_eq!(result.unwrap().unwrap()[0].id, 201625);
    }

    // Favorite creation posts post_id form.
    let (request, result) = tokio::join!(
        stub.respond(200, &[], r#"{"post_id": 201625, "favorite_count": 16}"#),
        timeout(DEADLINE, client.set_favorite(201625, true, AUTH)),
    );
    assert_eq!(request.request_line(), "POST /favorites.json HTTP/1.1");
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    assert!(request.has_header("content-type: application/x-www-form-urlencoded"));
    assert_eq!(request.body(), "post_id=201625");
    result.unwrap().unwrap();

    // Favorite removal deletes /favorites/:id.json.
    let (request, result) = tokio::join!(
        stub.respond(204, &[], ""),
        timeout(DEADLINE, client.set_favorite(201625, false, AUTH)),
    );
    assert_eq!(
        request.request_line(),
        "DELETE /favorites/201625.json HTTP/1.1"
    );
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    result.unwrap().unwrap();

    // Rejected favorite body fails cleanly.
    let (_, result) = tokio::join!(
        stub.respond(200, &[], r#"{"success": false, "message": "nope"}"#),
        timeout(DEADLINE, client.set_favorite(201625, true, AUTH)),
    );
    assert!(matches!(result.unwrap(), Err(AsyncError::Rejected)));

    let empty_auth = floofgens_api::Auth {
        username: "reader",
        api_key: " ",
    };
    assert!(matches!(
        client.set_favorite(0, true, AUTH).await,
        Err(AsyncError::Invalid)
    ));
    assert!(matches!(
        client.set_favorite(1, true, empty_auth).await,
        Err(AsyncError::Invalid)
    ));
    assert!(matches!(
        client.favorites(None, 1, 10, Some(empty_auth)).await,
        Err(AsyncError::Invalid)
    ));
}

#[tokio::test]
async fn user_profile_reads_numeric_owner_and_preserves_missing_counts() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    assert!(matches!(
        client.user(0, None).await,
        Err(AsyncError::Invalid)
    ));
    let (request, result) = tokio::join!(
        stub.respond(
            200,
            &[],
            r#"{"id":77,"name":"Current","favorite_count":null,"comment_count":0}"#
        ),
        timeout(DEADLINE, client.user(77, None)),
    );
    assert_eq!(request.path(), "/users/77.json");
    let user = result.unwrap().unwrap();
    assert_eq!(user.name, "Current");
    assert_eq!(user.favorite_count, None);
    assert_eq!(user.post_upload_count, None);
    assert_eq!(user.comment_count, Some(0));
}
#[tokio::test]
async fn pools_and_pool_decode_series_and_collection_metadata() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let pool_json = serde_json::json!({
        "id": 732,
        "name": "Fixtures",
        "creator_id": 63,
        "description": "Pool description",
        "is_active": true,
        "post_ids": [201625, 201626],
        "created_at": "2026-12-01T00:00:00Z",
        "updated_at": "2026-12-02T00:00:00Z",
        "category": "series",
        "creator_name": "kbi",
        "post_count": 2
    })
    .to_string();
    let list_body = format!("[{}]", pool_json);
    let query = PoolQuery {
        name_matches: Some("Fix*".into()),
        description_matches: Some("desc".into()),
        ids: Some(vec![732, 733]),
        creator_name: Some("kbi".into()),
        creator_id: Some(63),
        is_active: Some(true),
        category: Some(PoolCategory::Series),
        order: Some(PoolOrder::PostCount),
        limit: Some(25),
        page: PostPage::Number(2),
    };
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &list_body),
        timeout(DEADLINE, client.pools(&query, Some(AUTH))),
    );
    assert_eq!(request.path(), "/pools.json");
    let query = request.query().unwrap();
    assert!(query.contains("search%5Bname_matches%5D=Fix*"), "{query}");
    assert!(
        query.contains("search%5Bdescription_matches%5D=desc"),
        "{query}"
    );
    assert!(query.contains("search%5Bid%5D=732%2C733"), "{query}");
    assert!(query.contains("search%5Bcreator_name%5D=kbi"), "{query}");
    assert!(query.contains("search%5Bcreator_id%5D=63"), "{query}");
    assert!(query.contains("search%5Bis_active%5D=true"), "{query}");
    assert!(query.contains("search%5Bcategory%5D=series"), "{query}");
    assert!(query.contains("search%5Border%5D=post_count"), "{query}");
    assert!(query.contains("limit=25"), "{query}");
    assert!(query.contains("page=2"), "{query}");
    let pools = result.unwrap().unwrap();
    assert_eq!(pools.len(), 1);
    assert_eq!(pools[0].id, 732);
    assert_eq!(pools[0].name, "Fixtures");
    assert_eq!(pools[0].category, "series");
    assert_eq!(pools[0].post_ids, vec![201625, 201626]);
    assert_eq!(pools[0].post_count, 2);
    assert!(pools[0].is_active);
    assert_eq!(pools[0].creator_id, Some(63));
    assert_eq!(pools[0].creator_name.as_deref(), Some("kbi"));

    // Empty query defaults: no search params, enveloped object accepted.
    let enveloped_pools = format!(r#"{{"pools": [{}]}}"#, pool_json);
    let default_query = PoolQuery::default();
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &enveloped_pools),
        timeout(DEADLINE, client.pools(&default_query, None)),
    );
    assert_eq!(request.path(), "/pools.json");
    assert_eq!(result.unwrap().unwrap()[0].id, 732);

    // Invalid pool query inputs are rejected before sending.
    for query in [
        PoolQuery {
            ids: Some(vec![]),
            ..Default::default()
        },
        PoolQuery {
            ids: Some(vec![1, 0]),
            ..Default::default()
        },
        PoolQuery {
            creator_id: Some(0),
            ..Default::default()
        },
        PoolQuery {
            page: PostPage::Before(0),
            ..Default::default()
        },
    ] {
        assert!(matches!(
            client.pools(&query, None).await,
            Err(AsyncError::Invalid)
        ));
    }

    // Pool detail accepts raw and enveloped objects.
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &pool_json),
        timeout(DEADLINE, client.pool(732, Some(AUTH))),
    );
    assert_eq!(request.path(), "/pools/732.json");
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    assert_eq!(result.unwrap().unwrap().name, "Fixtures");

    let enveloped_pool = format!(r#"{{"pool": {}}}"#, pool_json);
    let (_, result) = tokio::join!(
        stub.respond(200, &[], &enveloped_pool),
        timeout(DEADLINE, client.pool(732, None)),
    );
    assert_eq!(result.unwrap().unwrap().id, 732);

    assert!(matches!(
        client.pool(0, None).await,
        Err(AsyncError::Invalid)
    ));
}

#[tokio::test]
async fn tags_query_and_suggestions_avoid_autocomplete_traps() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let tag_json = serde_json::json!({
        "id": 123,
        "name": "kbi",
        "category": 1,
        "post_count": 500,
        "related_tags": null,
        "related_tags_updated_at": null,
        "is_locked": false,
        "created_at": null,
        "updated_at": null
    })
    .to_string();
    let tag = &tag_json;

    // Full query supports name, name_matches, category, order, hide_empty, limit, page.
    let query = TagQuery {
        name: Some("canine,anthro".into()),
        name_matches: Some("k*".into()),
        category: Some(TagCategory::Artist),
        order: Some(TagOrder::Count),
        hide_empty: Some(true),
        limit: Some(20),
        page: PostPage::Number(2),
    };
    let body = format!("[{}]", tag);
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &body),
        timeout(DEADLINE, client.tags(&query, Some(AUTH))),
    );
    assert_eq!(request.path(), "/tags.json");
    let q = request.query().unwrap();
    assert!(q.contains("search%5Bname%5D=canine%2Canthro"), "{q}");
    assert!(q.contains("search%5Bname_matches%5D=k*"), "{q}");
    assert!(q.contains("search%5Bcategory%5D=1"), "{q}");
    assert!(q.contains("search%5Border%5D=count"), "{q}");
    assert!(q.contains("search%5Bhide_empty%5D=true"), "{q}");
    assert!(q.contains("limit=20"), "{q}");
    assert!(q.contains("page=2"), "{q}");
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    let tags = result.unwrap().unwrap();
    assert_eq!(tags.len(), 1);
    assert_eq!(tags[0].id, 123);
    assert_eq!(tags[0].name, "kbi");
    assert_eq!(tags[0].category, 1);
    assert_eq!(tags[0].post_count, 500);
    assert!(!tags[0].is_locked);

    // Generic suggestions use /tags.json (not /tags/autocomplete.json) with 20-item cap.
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &body),
        timeout(DEADLINE, client.suggestions("a", 20, Some(AUTH))),
    );
    assert_eq!(request.path(), "/tags.json");
    let q = request.query().unwrap();
    assert!(q.contains("search%5Bname_matches%5D=a*"), "{q}");
    assert!(q.contains("search%5Border%5D=count"), "{q}");
    assert!(q.contains("search%5Bhide_empty%5D=true"), "{q}");
    assert!(q.contains("limit=20"), "{q}");
    assert!(!q.contains("category"), "{q}");
    assert_eq!(result.unwrap().unwrap()[0].name, "kbi");

    // Artist suggestions add category=1.
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &body),
        timeout(DEADLINE, client.artist_suggestions("ca", 20, Some(AUTH))),
    );
    assert_eq!(request.path(), "/tags.json");
    let q = request.query().unwrap();
    assert!(q.contains("search%5Bname_matches%5D=ca*"), "{q}");
    assert!(q.contains("search%5Bcategory%5D=1"), "{q}");
    assert!(q.contains("search%5Border%5D=count"), "{q}");
    assert!(q.contains("search%5Bhide_empty%5D=true"), "{q}");
    assert!(q.contains("limit=20"), "{q}");
    assert_eq!(result.unwrap().unwrap()[0].name, "kbi");

    // Invalid tag query inputs rejected before sending.
    for query in [
        TagQuery {
            page: PostPage::Before(0),
            ..Default::default()
        },
        TagQuery {
            page: PostPage::After(0),
            ..Default::default()
        },
    ] {
        assert!(matches!(
            client.tags(&query, None).await,
            Err(AsyncError::Invalid)
        ));
    }
}

#[tokio::test]
async fn tag_counts_look_up_exact_batch_by_name() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let body = r#"[
        {"id": 1, "name": "canine", "category": 5, "post_count": 42},
        {"id": 2, "name": "anthro", "category": 0, "post_count": 17},
        {"id": 3, "name": "missing", "category": 0, "post_count": -1},
        {"id": 4, "name": null, "category": 0, "post_count": 3}
    ]"#;
    let names = vec!["canine".to_owned(), "anthro".to_owned()];
    let (request, result) = tokio::join!(
        stub.respond(200, &[], body),
        timeout(DEADLINE, client.tag_counts(&names)),
    );
    assert_eq!(request.path(), "/tags.json");
    let q = request.query().unwrap();
    assert!(q.contains("search%5Bname%5D=canine%2Canthro"), "{q}");
    assert!(q.contains("limit=100"), "{q}");
    let counts = result.unwrap().unwrap();
    assert_eq!(counts.get("canine"), Some(&42));
    assert_eq!(counts.get("anthro"), Some(&17));
    assert!(!counts.contains_key("missing"));
    assert!(!counts.contains_key(""));

    assert!(client.tag_counts(&[]).await.unwrap().is_empty());
    let too_many = vec!["tag".to_owned(); 101];
    assert!(matches!(
        client.tag_counts(&too_many).await,
        Err(AsyncError::Invalid)
    ));
}

#[tokio::test]
async fn notes_filter_by_post_and_active_flag() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let note_json = serde_json::json!({
        "id": 330,
        "creator_id": 63,
        "post_id": 201625,
        "x": 10,
        "y": 20,
        "width": 300,
        "height": 120,
        "is_active": true,
        "body": "translated text",
        "created_at": "2026-12-20T00:00:00Z",
        "updated_at": "2026-12-21T00:00:00Z",
        "version": 2,
        "creator_name": "kbi"
    })
    .to_string();
    let body = format!("[{}]", note_json);
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &body),
        timeout(DEADLINE, client.notes(201625, Some(AUTH))),
    );
    assert_eq!(request.path(), "/notes.json");
    let query = request.query().unwrap();
    assert!(query.contains("search%5Bpost_id%5D=201625"), "{query}");
    assert!(query.contains("search%5Bis_active%5D=true"), "{query}");
    assert!(query.contains("limit=320"), "{query}");
    let notes = result.unwrap().unwrap();
    assert_eq!(notes.len(), 1);
    let note = &notes[0];
    assert_eq!(note.id, 330);
    assert_eq!(note.post_id, 201625);
    assert_eq!(
        (note.x, note.y, note.width, note.height),
        (10, 20, 300, 120)
    );
    assert!(note.is_active);
    assert_eq!(note.body, "translated text");
    assert_eq!(note.version, 2);
    assert_eq!(note.creator_id, Some(63));
    assert_eq!(note.creator_name.as_deref(), Some("kbi"));

    assert!(matches!(
        client.notes(0, None).await,
        Err(AsyncError::Invalid)
    ));
}

#[tokio::test]
async fn retry_after_keeps_http_status_and_full_server_delay() {
    let stub = Stub::bind().await;
    let future_date = httpdate::fmt_http_date(SystemTime::now() + Duration::from_secs(600));
    for (status, header, expected) in [
        (429, "17", Some(17..=17)),
        (503, future_date.as_str(), Some(598..=600)),
        (429, future_date.as_str(), Some(598..=600)),
        (429, "Sun, 06 Nov 1994 08:49:37 GMT", Some(0..=0)),
        (503, "0", Some(0..=0)),
        (503, "+2", None),
        (403, "17", None),
        (503, "", None),
    ] {
        let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
        let headers = [("Retry-After", header)];
        let (request, result) = tokio::join!(
            stub.respond(status, &headers, ""),
            timeout(DEADLINE, client.verify(AUTH)),
        );
        assert!(request.starts_with("GET /users/me.json HTTP/1.1\r\n"));
        let error = result.unwrap().unwrap_err();
        assert_eq!(error.status(), Some(status));
        assert_eq!(
            error.to_string(),
            format!("Floofgens returned HTTP {status}")
        );
        match expected {
            Some(range) => {
                let delay = error.retry_after().unwrap().as_secs();
                assert!(
                    range.contains(&delay),
                    "status {status} header {header:?} yielded {delay}s"
                );
            }
            None => {
                assert_eq!(error.retry_after(), None);
                assert!(matches!(error, AsyncError::Status(code) if code == status));
            }
        }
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
    let client = AsyncClient::with_test_config("floofgens-api test", config).unwrap();
    let changes = serde_json::json!({ "profile_about": "hello" });
    let update = tokio::spawn(async move { client.update_settings(42, &changes, AUTH).await });

    for (method_path, status, headers) in [
        ("PATCH /api/users/42.json ", 204, &[][..]),
        (
            "GET /api/users/me.json ",
            503,
            &[("Retry-After", "120")][..],
        ),
    ] {
        assert_eq!(
            timeout(DEADLINE, events.recv()).await.unwrap(),
            Some(LimiterEvent::Acquire(origin.clone()))
        );
        assert!(timeout(Duration::ZERO, stub.listener().accept())
            .await
            .is_err());
        gate.permits.add_permits(1);
        let request = stub.respond(status, headers, "").await;
        assert!(request.starts_with(method_path), "{request}");
    }
    let error = timeout(DEADLINE, update)
        .await
        .unwrap()
        .unwrap()
        .unwrap_err();
    assert_eq!(error.status(), Some(503));
    assert_eq!(error.retry_after(), Some(Duration::from_secs(120)));
    assert_eq!(
        events.try_recv().unwrap(),
        LimiterEvent::RetryAfter(origin, Duration::from_secs(120))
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
    let client = AsyncClient::with_test_base_url("floofgens-api test", &origin)
        .unwrap()
        .with_rate_limiter(gate.clone());
    let changes = serde_json::json!({ "profile_about": "hello" });
    let update = tokio::spawn({
        let client = client.clone();
        async move { client.update_settings(42, &changes, AUTH).await }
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
    assert!(timeout(Duration::ZERO, stub.listener().accept())
        .await
        .is_err());

    gate.permits.add_permits(1);
    let (get, result) = tokio::join!(
        stub.respond(200, &[], r#"{"id":42,"name":"reader"}"#),
        timeout(DEADLINE, client.settings(AUTH)),
    );
    assert!(get.starts_with("GET /users/me.json "));
    assert_eq!(result.unwrap().unwrap().id, 42);
}

#[tokio::test]
async fn search_requests_extended_v2_and_decodes_post_blueprint() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let body = format!("[{}]", full_v2_video_post());
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &body),
        timeout(
            DEADLINE,
            client.search("rating:s canine", 2, 500, Some(AUTH)),
        ),
    );
    assert_eq!(request.path(), "/posts.json");
    let query = request.query().unwrap();
    assert!(query.contains("tags=rating%3As+canine"), "{query}");
    assert!(query.contains("page=2"), "{query}");
    assert!(query.contains("limit=320"), "{query}");
    assert!(query.contains("mode=extended"), "{query}");
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));

    let posts = result.unwrap().unwrap();
    assert_eq!(posts.len(), 1);
    let post = &posts[0];
    assert_eq!(post.id, 201625);
    assert_eq!(post.rating, "e");
    assert_eq!(post.locked_tags, vec!["lore:test"]);
    assert_eq!(
        post.sources,
        vec!["https://fixture.example/one", "https://fixture.example/two"]
    );
    assert_eq!(post.description.as_deref(), Some("Fixture description"));
    assert_eq!(post.pools, vec![732, 900]);
    assert_eq!(post.uploader_id, Some(63));
    assert_eq!(post.uploader_name.as_deref(), Some("kbi"));
    assert_eq!(post.approver_id, Some(7));

    // Categorized 9-group tags in canonical Floofgens order
    let categories: Vec<&str> = post.tags.iter().map(|(category, _)| category).collect();
    assert_eq!(
        categories,
        [
            "general",
            "artist",
            "contributor",
            "copyright",
            "character",
            "species",
            "invalid",
            "meta",
            "lore"
        ]
    );
    assert_eq!(categories, TAG_CATEGORIES);
    assert_eq!(post.tags.general, vec!["one", "two"]);
    assert_eq!(post.tags.artist, vec!["kbi"]);
    assert_eq!(post.tags.contributor, vec!["helper"]);
    assert_eq!(post.tags.copyright, vec!["franchise"]);
    assert_eq!(post.tags.character, vec!["protagonist"]);
    assert_eq!(post.tags.species, vec!["canine"]);
    assert!(post.tags.invalid.is_empty());
    assert_eq!(post.tags.meta, vec!["highres"]);
    assert_eq!(post.tags.lore, vec!["floof"]);
    assert_eq!(post.tags.get("artist"), vec!["kbi"].as_slice());
    assert!(post.tags.get("unknown").is_empty());

    // files.{meta, original, preview, sample, video}
    assert_eq!(post.files.meta.ext, "webm");
    assert_eq!(post.files.meta.size, Some(8_192_000));
    assert_eq!(post.files.meta.duration, Some(12.5));
    assert_eq!(post.files.meta.has_sample, true);
    assert_eq!(post.files.original.width, 1920);
    assert_eq!(post.files.original.height, 1080);
    assert_eq!(
        post.files.original.url.as_deref(),
        Some("https://static1.floofgens.net/data/original/bc/64/file.webm")
    );
    assert_eq!(post.files.preview.width, 425);
    assert_eq!(post.files.preview.height, 239);
    assert_eq!(
        post.files.preview.webp.as_deref(),
        Some("https://static1.floofgens.net/data/preview/bc/64/file.webp")
    );
    assert_eq!(
        post.files.preview.jpg.as_deref(),
        Some("https://static1.floofgens.net/data/preview/bc/64/file.jpg")
    );
    assert_eq!(
        post.files.sample.webp.as_deref(),
        Some("https://static1.floofgens.net/data/sample/bc/64/file.webp")
    );
    let video = post.files.video.as_ref().expect("video media");
    assert!(video.has);
    let original_video = video.original.as_ref().expect("video original");
    assert_eq!(original_video.fps, Some(60.0));
    assert_eq!(original_video.codec.as_deref(), Some("vp9"));
    assert_eq!(original_video.size, Some(8_192_000));
    assert_eq!(original_video.width, Some(1920));
    assert_eq!(original_video.height, Some(1080));
    assert_eq!(
        original_video.url.as_deref(),
        Some("https://static1.floofgens.net/data/original/bc/64/file.webm")
    );
    assert_eq!(video.variants["mp4"].codec.as_deref(), Some("avc1.4D401E"));
    assert_eq!(
        video.variants["mp4"].url.as_deref(),
        Some("https://static1.floofgens.net/data/sample/bc/64/file_alt.mp4")
    );
    assert_eq!(video.samples["480p"].height, Some(480));
    assert_eq!(video.samples["720p"].height, Some(720));
    assert_eq!(
        video.samples["720p"].url.as_deref(),
        Some("https://static1.floofgens.net/data/sample/bc/64/file_720p.webm")
    );

    // stats, flags, has, relationships
    assert_eq!(post.stats.score.total, 38);
    assert_eq!(post.stats.score.up, 40);
    assert_eq!(post.stats.score.down, 2);
    assert_eq!(post.stats.fav_count, 15);
    assert!(post.stats.is_favorited);
    assert_eq!(post.stats.vote, Some(1));
    assert_eq!(post.stats.comment_count, 4);
    assert_eq!(post.stats.hotness, Some(12.25));
    assert!(post.flags.status_locked);
    assert!(!post.flags.deleted);
    assert!(post.has.parent && post.has.children && post.has.active_children);
    assert!(post.has.notes && post.has.sample);
    assert_eq!(post.relationships.parent_id, Some(201600));
    assert_eq!(post.relationships.children, vec![201630, 201631]);
}

#[tokio::test]
async fn deleted_or_invisible_post_decodes_nullable_media_urls() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let body = format!("[{}]", deleted_post_with_null_media());
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &body),
        timeout(DEADLINE, client.search("status:deleted", 1, 1, None)),
    );
    assert!(request.query().unwrap().contains("mode=extended"));
    let post = &result.unwrap().unwrap()[0];
    assert_eq!(post.id, 201700);
    assert!(post.flags.deleted);
    assert_eq!(post.files.meta.ext, "");
    assert_eq!(post.files.meta.duration, None);
    assert!(!post.files.meta.has_sample);
    assert_eq!(post.files.original.url, None);
    assert_eq!(post.files.preview.jpg, None);
    assert_eq!(post.files.preview.webp, None);
    assert_eq!(post.files.sample.jpg, None);
    assert_eq!(post.files.sample.webp, None);
    assert_eq!(post.files.video, None);
    assert_eq!(post.description, None);
    assert_eq!(post.uploader_id, None);
    assert_eq!(post.uploader_name, None);
    assert_eq!(post.updated_at, None);
}

#[tokio::test]
async fn post_requests_mode_extended_and_accepts_enveloped_or_direct_objects() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let post_json = full_v2_video_post();
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &post_json),
        timeout(DEADLINE, client.post(201625, Some(AUTH))),
    );
    assert_eq!(request.path(), "/posts/201625.json");
    assert_eq!(request.query(), Some("mode=extended"));
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    assert_eq!(result.unwrap().unwrap().id, 201625);

    let enveloped = format!(r#"{{"post": {}}}"#, deleted_post_with_null_media());
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &enveloped),
        timeout(DEADLINE, client.post(201700, None)),
    );
    assert_eq!(request.path(), "/posts/201700.json");
    assert!(!request.has_header_name("authorization"));
    assert_eq!(result.unwrap().unwrap().id, 201700);
}

#[tokio::test]
async fn list_endpoints_accept_bare_arrays_and_paginated_envelopes() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let enveloped = format!(r#"{{"posts": [{}]}}"#, deleted_post_with_null_media());
    let (request, result) = tokio::join!(
        stub.respond(200, &[], &enveloped),
        timeout(
            DEADLINE,
            client.search_page("rating:s", PostPage::After(201699), 2, None),
        ),
    );
    let query = request.query().unwrap();
    assert!(query.contains("page=a201699"), "{query}");
    assert!(query.contains("mode=extended"), "{query}");
    assert_eq!(result.unwrap().unwrap()[0].id, 201700);

    let (request, result) = tokio::join!(
        stub.respond(200, &[], "[]"),
        timeout(
            DEADLINE,
            client.search_page("rating:s", PostPage::Before(201625), 2, None),
        ),
    );
    assert!(request.query().unwrap().contains("page=b201625"));
    assert!(result.unwrap().unwrap().is_empty());
}

#[tokio::test]
async fn validates_inputs_before_sending_and_propagates_http_errors() {
    let stub = Stub::bind().await;
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let empty_auth = floofgens_api::Auth {
        username: "reader",
        api_key: "   ",
    };
    for (page, auth) in [
        (PostPage::Before(0), None),
        (PostPage::After(0), None),
        (PostPage::Number(1), Some(empty_auth)),
    ] {
        assert!(matches!(
            client.search_page("rating:s", page, 1, auth).await,
            Err(AsyncError::Invalid)
        ));
    }
    for id in [0] {
        assert!(matches!(
            client.post(id, None).await,
            Err(AsyncError::Invalid)
        ));
    }
    // Numbered page 0 behaves like page 1; limit is clamped to 1..=320.
    let (request, result) = tokio::join!(
        stub.respond(200, &[], "[]"),
        timeout(DEADLINE, client.search("", 0, 0, None)),
    );
    let query = request.query().unwrap();
    assert!(query.contains("page=1"), "{query}");
    assert!(query.contains("limit=1"), "{query}");
    assert!(query.contains("tags="), "{query}");
    assert!(result.unwrap().unwrap().is_empty());

    for (status, expected) in [
        (400, AsyncError::Status(400)),
        (401, AsyncError::Status(401)),
        (403, AsyncError::Status(403)),
        (404, AsyncError::Status(404)),
        (410, AsyncError::Status(410)),
        (422, AsyncError::Status(422)),
    ] {
        let (_, result) = tokio::join!(
            stub.respond(status, &[], r#"{"success":false}"#),
            timeout(DEADLINE, client.post(1, None)),
        );
        let error = result.unwrap().unwrap_err();
        assert_eq!(error.status(), Some(status));
        assert_eq!(
            std::mem::discriminant(&error),
            std::mem::discriminant(&expected)
        );
    }
    let (_, result) = tokio::join!(
        stub.respond(200, &[], "not json"),
        timeout(DEADLINE, client.post(1, None)),
    );
    assert!(matches!(result.unwrap(), Err(AsyncError::Decode(_))));
}

#[tokio::test]
async fn redirects_are_not_followed_and_do_not_forward_credentials() {
    let stub = Stub::bind().await;
    let target = Stub::bind().await;
    let location = format!("{}/target", target.origin());
    let headers = [("Location", location.as_str())];
    let client = AsyncClient::with_test_base_url("floofgens-api test", &stub.origin()).unwrap();
    let (request, result) = tokio::join!(
        stub.respond(301, &headers, ""),
        timeout(DEADLINE, client.post(201625, Some(AUTH))),
    );
    assert!(request.has_header("authorization: Basic cmVhZGVyOmV4YW1wbGUta2V5"));
    assert!(matches!(result.unwrap(), Err(AsyncError::Status(301))));
    assert!(timeout(Duration::ZERO, target.listener().accept())
        .await
        .is_err());
}
