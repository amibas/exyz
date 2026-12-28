use std::time::Duration;

use tokio::time::Instant;

use crate::client::{
    check_identity, ensure_not_rejected, parse_json, parse_list, parse_suggestions,
    pool_query_params,
};
use crate::config::STATIC_MEDIA_BASE;
use crate::limiter::plan_slot;
use crate::post::{Post, RawPost};
use crate::{AsyncError, Error, Page, PoolCategory, PoolOrder, PoolQuery};
#[cfg(feature = "blocking")]
use crate::{
    Client, NoteEdit, NoteQuery, PoolDraft, PoolUpdate, PostFlagDraft, PostFlagQuery, PostUpdate,
    TagQuery, TagRelationQuery, UploadDraft,
};

fn parse_post(json: &str) -> Result<Post, AsyncError> {
    let raw: RawPost = parse_json(json.as_bytes())?;
    Ok(Post::from_raw(raw, Some(STATIC_MEDIA_BASE)))
}

fn parse_posts(json: &str) -> Result<Vec<Post>, AsyncError> {
    let raw: Vec<RawPost> = parse_json(json.as_bytes())?;
    Ok(raw
        .into_iter()
        .map(|post| Post::from_raw(post, Some(STATIC_MEDIA_BASE)))
        .collect())
}

#[test]
fn post_preserves_pool_and_parent_child_ids() {
    let post = parse_post(
        r#"{"id":40,"pools":[14,9],"relationships":{"parent_id":21,"children":[52,41]}}"#,
    )
    .unwrap();
    let json = serde_json::to_value(post).unwrap();
    assert_eq!(json["pool_ids"], serde_json::json!([14, 9]));
    assert_eq!(json["parent_id"], 21);
    assert_eq!(json["child_ids"], serde_json::json!([52, 41]));

    for response in [
        r#"{"id":40}"#,
        r#"{"id":40,"pools":null,"relationships":null}"#,
    ] {
        let post = parse_post(response).unwrap();
        assert!(post.pool_ids.is_empty() && post.child_ids.is_empty());
        assert_eq!(post.parent_id, None);
    }
}

#[test]
fn post_urls_fallback_to_md5_when_file_urls_are_null() {
    let post = parse_post(
        r#"{
            "id": 6923266,
            "files": {
                "meta": {"md5": "f4d6de5d4e856519ba735f7989432167", "ext": "gif", "size": 2965585, "has_sample": false},
                "original": {"width": 1440, "height": 1080, "url": null},
                "preview": {"width": 341, "height": 256, "jpg": null, "webp": null},
                "sample": {"width": 1440, "height": 1080, "jpg": null, "webp": null}
            },
            "rating": "e"
        }"#,
    )
    .unwrap();
    assert_eq!(
        post.original,
        "https://static1.e621.net/data/f4/d6/f4d6de5d4e856519ba735f7989432167.gif"
    );
    assert_eq!(
        post.preview,
        "https://static1.e621.net/data/preview/f4/d6/f4d6de5d4e856519ba735f7989432167.jpg"
    );
    assert!(post.sample.is_empty());
}

#[test]
fn still_fixture_maps_contract_and_serializes_flat() {
    let fixture = r#"[
        {
            "id": 6930554,
            "files": {
                "meta": {"md5": "809c05038948c20545e8dc41aff21b80", "ext": "png", "size": 4666905, "duration": null, "has_sample": true},
                "original": {"width": 3000, "height": 2000, "url": "https://static1.e621.net/data/80/9c/809c05038948c20545e8dc41aff21b80.png"},
                "preview": {"width": 384, "height": 256, "jpg": "https://static1.e621.net/data/preview/80/9c/809c05038948c20545e8dc41aff21b80.jpg", "webp": "https://static1.e621.net/data/preview/80/9c/809c05038948c20545e8dc41aff21b80.webp"},
                "sample": {"width": 1275, "height": 850, "jpg": "https://static1.e621.net/data/sample/80/9c/809c05038948c20545e8dc41aff21b80.jpg", "webp": "https://static1.e621.net/data/sample/80/9c/809c05038948c20545e8dc41aff21b80.webp"}
            },
            "stats": {"score": {"up": 7, "down": 0, "total": 7}, "fav_count": 7, "is_favorited": false},
            "rating": "s",
            "has": {"notes": true},
            "description": "",
            "tags": {
                "general": ["ambiguous_gender", "brown_body"],
                "artist": ["t72b"],
                "contributor": [],
                "copyright": ["hasbro", "my_little_pony"],
                "character": [],
                "species": ["earth_pony"],
                "invalid": [],
                "meta": ["hi_res"],
                "lore": []
            }
        }
    ]"#;

    let posts = parse_posts(fixture).unwrap();
    assert_eq!(posts.len(), 1);
    let post = &posts[0];
    assert_eq!(post.id, 6930554);
    assert_eq!(
        post.preview,
        "https://static1.e621.net/data/preview/80/9c/809c05038948c20545e8dc41aff21b80.jpg"
    );
    assert_eq!(
        post.sample,
        "https://static1.e621.net/data/sample/80/9c/809c05038948c20545e8dc41aff21b80.jpg"
    );
    assert_eq!(
        post.original,
        "https://static1.e621.net/data/80/9c/809c05038948c20545e8dc41aff21b80.png"
    );
    assert_eq!(post.video, "");
    assert_eq!(post.ext, "png");
    assert_eq!(post.width, 3000);
    assert_eq!(post.height, 2000);
    assert_eq!(post.score, 7);
    assert_eq!(post.favorites, 7);
    assert_eq!(post.rating, "s");
    assert!(post.has_notes);
    assert_eq!(post.artists, vec!["t72b"]);
    assert_eq!(
        post.tags,
        vec![
            "ambiguous_gender",
            "brown_body",
            "t72b",
            "hasbro",
            "my_little_pony",
            "earth_pony",
            "hi_res"
        ]
    );
    assert_eq!(post.description, "");
    assert!(!post.favorited);

    let value = serde_json::to_value(post).unwrap();
    let object = value.as_object().unwrap();
    let mut keys: Vec<&str> = object.keys().map(String::as_str).collect();
    keys.sort_unstable();
    let mut expected = vec![
        "id",
        "preview",
        "sample",
        "original",
        "video",
        "video_sources",
        "ext",
        "width",
        "height",
        "score",
        "vote",
        "favorites",
        "rating",
        "artists",
        "tags",
        "tag_groups",
        "uploader_id",
        "uploader_name",
        "description",
        "favorited",
        "pool_ids",
        "parent_id",
        "child_ids",
        "has_notes",
    ];
    expected.sort_unstable();
    assert_eq!(keys, expected);
    assert!(object["id"].is_u64());
    assert!(object["preview"].is_string());
    assert!(object["video"].is_string());
    assert_eq!(object["video_sources"], serde_json::json!([]));
    assert!(object["vote"].is_null());
    assert!(object["artists"].is_array());
    assert!(object["tags"].is_array());
    assert!(object["favorited"].is_boolean());
    assert_eq!(object["id"], 6930554);
}

#[test]
fn handles_null_and_missing_files_fields() {
    let sparse = parse_post(
        r#"{
            "id": 42,
            "files": {
                "meta": null,
                "original": null,
                "preview": {"jpg": null, "webp": "https://example.invalid/p.webp"},
                "sample": {"jpg": null, "webp": null},
                "video": {"has": false, "variants": null, "samples": {"720p": null}, "original": null}
            },
            "tags": {"artist": null, "general": ["solo", ""], "unknown_cat": ["extra"]},
            "stats": {"score": null, "fav_count": null, "is_favorited": null},
            "is_favorited": true
        }"#,
    )
    .unwrap();
    assert_eq!(sparse.id, 42);
    assert_eq!(sparse.preview, "https://example.invalid/p.webp");
    assert_eq!(sparse.sample, "");
    assert_eq!(sparse.original, "");
    assert_eq!(sparse.video, "");
    assert_eq!(sparse.ext, "");
    assert_eq!(sparse.width, 0);
    assert_eq!(sparse.height, 0);
    assert_eq!(sparse.score, 0);
    assert_eq!(sparse.favorites, 0);
    assert_eq!(sparse.rating, "");
    assert_eq!(sparse.description, "");
    assert!(sparse.artists.is_empty());
    assert_eq!(sparse.tags, vec!["solo", "extra"]);
    assert!(sparse.favorited);

    let minimal = parse_post(r#"{"id": 7, "files": null, "tags": null, "stats": null}"#).unwrap();
    assert_eq!(minimal.id, 7);
    assert_eq!(minimal.preview, "");
    assert_eq!(minimal.sample, "");
    assert_eq!(minimal.original, "");
    assert_eq!(minimal.video, "");
    assert_eq!(minimal.ext, "");
    assert_eq!(minimal.width, 0);
    assert_eq!(minimal.height, 0);
    assert_eq!(minimal.score, 0);
    assert_eq!(minimal.favorites, 0);
    assert_eq!(minimal.rating, "");
    assert_eq!(minimal.artists, Vec::<String>::new());
    assert_eq!(minimal.tags, Vec::<String>::new());
    assert_eq!(minimal.description, "");
    assert!(!minimal.favorited);
    assert!(!minimal.has_notes);

    let fallback = parse_post(r#"{"id": 8, "files": null, "has_notes": true}"#).unwrap();
    assert!(fallback.has_notes);
    let explicit_false =
        parse_post(r#"{"id": 9, "files": null, "has": {"notes": false}, "has_notes": true}"#)
            .unwrap();
    assert!(!explicit_false.has_notes);

    let value = serde_json::to_value(&minimal).unwrap();
    assert_eq!(value["tag_groups"], serde_json::json!([]));
}

#[test]
fn prefers_mp4_variant_and_falls_back_for_video() {
    let with_variant = parse_post(
        r#"{
            "id": 9,
            "files": {
                "meta": {"ext": "webm"},
                "original": {"width": 1920, "height": 1080, "url": "https://example.invalid/orig.webm"},
                "preview": {"jpg": "https://example.invalid/p.jpg", "webp": "https://example.invalid/p.webp"},
                "sample": {"jpg": "https://example.invalid/s.jpg", "webp": "https://example.invalid/s.webp"},
                "video": {
                    "has": true,
                    "original": {"url": "https://example.invalid/orig.webm"},
                    "variants": {
                        "webm": {"url": "https://example.invalid/alt.webm"},
                        "mp4": {"url": "https://example.invalid/alt.mp4"}
                    },
                    "samples": {
                        "480p": {"url": "https://example.invalid/480p.mp4"},
                        "720p": {"url": "https://example.invalid/720p.mp4"}
                    }
                }
            },
            "stats": {"score": {"up": 1, "down": 3, "total": -2}, "fav_count": 1, "is_favorited": true}
        }"#,
    )
    .unwrap();
    assert_eq!(with_variant.video, "https://example.invalid/alt.mp4");
    assert_eq!(
        with_variant
            .video_sources
            .iter()
            .map(|s| s.kind.as_str())
            .collect::<Vec<_>>(),
        vec!["original", "mp4", "webm", "720p", "480p"]
    );
    assert_eq!(
        with_variant.video_sources[0].url,
        "https://example.invalid/orig.webm"
    );
    assert_eq!(
        with_variant.video_sources[1].url,
        "https://example.invalid/alt.mp4"
    );
    assert_eq!(with_variant.preview, "https://example.invalid/p.jpg");
    assert_eq!(with_variant.sample, "https://example.invalid/s.jpg");
    assert_eq!(with_variant.width, 1920);
    assert_eq!(with_variant.height, 1080);
    assert_eq!(with_variant.score, -2);
    assert_eq!(with_variant.favorites, 1);
    assert!(with_variant.favorited);

    let sample_fallback = parse_post(
        r#"{
            "id": 10,
            "files": {
                "meta": {"ext": "webm"},
                "original": {"url": "https://example.invalid/orig.webm"},
                "video": {
                    "variants": {"webm": {"url": "https://example.invalid/alt.webm"}, "mp4": null},
                    "samples": {
                        "720p": {"url": "https://example.invalid/720p.mp4"},
                        "480p": {"url": "https://example.invalid/480p.mp4"}
                    }
                }
            }
        }"#,
    )
    .unwrap();
    assert_eq!(sample_fallback.video, "https://example.invalid/720p.mp4");

    let original_fallback = parse_post(
        r#"{
            "id": 11,
            "files": {
                "meta": {"ext": "webm"},
                "original": {"url": "https://example.invalid/orig.webm"},
                "video": {
                    "variants": {},
                    "samples": {},
                    "original": {"url": "https://example.invalid/video-original.webm"}
                }
            }
        }"#,
    )
    .unwrap();
    assert_eq!(
        original_fallback.video,
        "https://example.invalid/video-original.webm"
    );

    let ext_fallback = parse_post(
        r#"{
            "id": 12,
            "files": {
                "meta": {"ext": "webm"},
                "original": {"url": "https://example.invalid/orig.webm"},
                "video": null
            }
        }"#,
    )
    .unwrap();
    assert_eq!(ext_fallback.video, "https://example.invalid/orig.webm");
    assert_eq!(ext_fallback.video_sources.len(), 1);
    assert_eq!(ext_fallback.video_sources[0].kind, "original");
    assert_eq!(
        ext_fallback.video_sources[0].url,
        "https://example.invalid/orig.webm"
    );

    let still_with_video_object = parse_post(
        r#"{
            "id": 13,
            "files": {
                "meta": {"ext": "jpg"},
                "original": {"url": "https://example.invalid/img.jpg"},
                "video": {"variants": null, "samples": null, "original": null}
            }
        }"#,
    )
    .unwrap();
    assert_eq!(still_with_video_object.video, "");
    assert!(still_with_video_object.video_sources.is_empty());
}

#[test]
fn flattens_tags_in_category_order_with_unknown_categories() {
    let post = parse_post(
        r#"{
            "id": 5,
            "tags": {
                "z_cat": ["z"],
                "meta": ["hi_res"],
                "general": ["solo", ""],
                "artist": ["alice"],
                "a_cat": ["a"],
                "species": ["canine"],
                "character": null
            }
        }"#,
    )
    .unwrap();
    assert_eq!(post.artists, vec!["alice"]);
    assert_eq!(
        serde_json::to_value(&post.tag_groups).unwrap(),
        serde_json::json!([
            ["general", 1],
            ["artist", 1],
            ["species", 1],
            ["meta", 1],
            ["a_cat", 1],
            ["z_cat", 1]
        ])
    );
    assert_eq!(
        post.tags,
        vec!["solo", "alice", "canine", "hi_res", "a", "z"]
    );
}

#[test]
fn parses_suggestion_shapes_and_orders_by_count() {
    let list = parse_suggestions(
        br#"[
            {"name": "low", "post_count": 1},
            {"name": "tie_b", "post_count": 5},
            {"name": "", "post_count": 100},
            {"name": "tie_a", "post_count": 5},
            {"name": "high", "post_count": 9},
            {"name": null, "post_count": 50}
        ]"#,
    )
    .unwrap();
    assert_eq!(list, vec!["high", "tie_b", "tie_a", "low"]);

    let legacy = parse_suggestions(br#"[{"name": "legacy", "count": 3}]"#).unwrap();
    assert_eq!(legacy, vec!["legacy"]);

    let wrapped =
        parse_suggestions(br#"{"tags": [{"name": "wrapped", "post_count": 2}]}"#).unwrap();
    assert_eq!(wrapped, vec!["wrapped"]);

    let empty_wrapped = parse_suggestions(br#"{"tags": []}"#).unwrap();
    assert!(empty_wrapped.is_empty());
}

#[test]
fn verifies_identity_payload() {
    assert!(matches!(
        check_identity(br#"{"id": null, "name": "Anonymous"}"#),
        Err(AsyncError::AuthenticationFailed)
    ));
    assert!(matches!(
        check_identity(br#"{"id": 12, "name": "anonymous"}"#),
        Err(AsyncError::AuthenticationFailed)
    ));
    assert!(matches!(check_identity(br#"{"id": 123}"#), Ok(())));
    assert!(matches!(
        check_identity(br#"{"id": 12, "name": "someone"}"#),
        Ok(())
    ));
    assert!(matches!(
        check_identity(b"not json"),
        Err(AsyncError::Json { .. })
    ));
    assert!(matches!(
        check_identity(br#"{"name": "someone"}"#),
        Err(AsyncError::AuthenticationFailed)
    ));
}

#[test]
fn mutation_body_checks_success_flag() {
    assert!(matches!(ensure_not_rejected(b""), Ok(())));
    assert!(matches!(ensure_not_rejected(b"  \n"), Ok(())));
    assert!(matches!(
        ensure_not_rejected(br#"{"post": {"id": 1}}"#),
        Ok(())
    ));
    assert!(matches!(
        ensure_not_rejected(br#"{"success": false, "reason": "duplicate"}"#),
        Err(AsyncError::RequestRejected)
    ));
    assert!(matches!(
        ensure_not_rejected(br#"{"success": true}"#),
        Ok(())
    ));
}

#[test]
fn errors_are_safe_english_and_expose_status() {
    let status = Error::Status { status: 401 };
    assert_eq!(status.to_string(), "server returned HTTP status 401");
    assert_eq!(status.status(), Some(401));

    let http = Error::Http { kind: "timeout" };
    assert_eq!(http.to_string(), "HTTP request failed: timeout");
    assert_eq!(http.status(), None);

    let json = Error::Json {
        kind: "syntax error",
    };
    assert_eq!(
        json.to_string(),
        "failed to parse server response: syntax error"
    );
    assert_eq!(json.status(), None);

    assert_eq!(
        Error::AuthenticationFailed.to_string(),
        "authentication failed"
    );
    assert_eq!(Error::AuthenticationFailed.status(), Some(401));
    assert_eq!(
        Error::RequestRejected.to_string(),
        "server rejected the request"
    );
    assert_eq!(Error::RequestRejected.status(), None);
    assert_eq!(Error::InvalidUserAgent.status(), None);

    let err = parse_posts("not json").unwrap_err();
    assert!(matches!(err, AsyncError::Json { .. }));
    assert_eq!(err.status(), None);
    assert!(!err.to_string().contains("secret"));
    assert!(!err.to_string().contains('?'));

    let missing_id = parse_post(r#"{"files": null}"#).unwrap_err();
    assert!(matches!(missing_id, AsyncError::Json { .. }));
    assert_eq!(missing_id.status(), None);
}

#[test]
fn rate_limiter_schedule_is_one_per_second() {
    let base = Instant::now();
    let interval = Duration::from_secs(1);
    let (initial_wait, next) = plan_slot(base, base, interval);
    assert_eq!(initial_wait, Duration::ZERO);
    assert_eq!(next, base + interval);
    let (wait, following) = plan_slot(next, base + Duration::from_millis(250), interval);
    assert_eq!(wait, Duration::from_millis(750));
    assert_eq!(following, base + 2 * interval);
    let late = following + Duration::from_millis(500);
    assert_eq!(
        plan_slot(following, late, interval),
        (Duration::ZERO, late + interval)
    );
}

#[test]
fn parses_list_envelopes_and_metadata_models() {
    let tags: Vec<crate::Tag> = parse_list(
        br#"[{"id":1,"name":"anthro","category":5,"post_count":3}]"#,
        "tags",
    )
    .unwrap();
    assert_eq!(tags[0].name, "anthro");
    let empty: Vec<crate::Tag> = parse_list(br#"{"tags":[]}"#, "tags").unwrap();
    assert!(empty.is_empty());

    let pool: crate::Pool = parse_json(br#"{"id":1,"name":"Series","post_ids":[2,3]}"#).unwrap();
    assert_eq!(pool.post_ids, vec![2, 3]);
    let flag: crate::PostFlag =
        parse_json(br#"{"id":1,"post_id":2,"reason":"x","is_resolved":false,"is_deletion":false}"#)
            .unwrap();
    assert_eq!(flag.post_id, 2);
    let note: crate::Note =
        parse_json(br#"{"id":1,"post_id":2,"x":3,"y":4,"width":5,"height":6,"body":"note"}"#)
            .unwrap();
    assert_eq!(note.body, "note");
    let relation: crate::TagRelation =
        parse_json(br#"{"id":1,"status":"active","antecedent_name":"a","consequent_name":"b"}"#)
            .unwrap();
    assert_eq!(relation.consequent_name, "b");
    let user: crate::User = parse_json(br#"{"id":1,"name":"test"}"#).unwrap();
    assert_eq!(user.name, "test");
    let vote: crate::CommentVoteResult = parse_json(br#"{"score":3,"our_score":1}"#).unwrap();
    assert_eq!(vote.score, 3);
}

#[test]
fn pool_query_params_serialize_filters_pagination_and_limit() {
    let params = pool_query_params(&PoolQuery {
        name_matches: Some("comic".into()),
        description_matches: Some("desc".into()),
        category: Some(PoolCategory::Series),
        order: Some(PoolOrder::PostCount),
        limit: Some(20),
        page: Page::Number(2),
        ..Default::default()
    })
    .unwrap();
    assert_eq!(
        params,
        vec![
            ("search[name_matches]", "comic".to_string()),
            ("search[description_matches]", "desc".to_string()),
            ("search[category]", "series".to_string()),
            ("search[order]", "post_count".to_string()),
            ("limit", "20".to_string()),
            ("page", "2".to_string()),
        ]
    );
    for page in [Page::Before(0), Page::After(0)] {
        assert!(matches!(
            pool_query_params(&PoolQuery {
                page,
                ..Default::default()
            }),
            Err(AsyncError::RequestRejected)
        ));
    }
}

#[cfg(feature = "blocking")]
#[test]
fn validates_new_request_parameters_before_sending() {
    let client = Client::new("exyz-e621-tests/1.0 (offline unit test)").unwrap();
    let auth = ("", "");
    assert_eq!(PoolQuery::default().page, Page::First);
    assert!(matches!(
        client.search_page("rating:s", Page::Before(0), 1, None),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.tags(
            &TagQuery {
                page: Page::After(0),
                ..Default::default()
            },
            None
        ),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.tag_aliases(
            &TagRelationQuery {
                antecedent_categories: Some(vec![]),
                ..Default::default()
            },
            None
        ),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.notes(
            &NoteQuery {
                post_id: Some(0),
                ..Default::default()
            },
            None
        ),
        Err(Error::RequestRejected)
    ));
    let bad_note = NoteEdit {
        x: 0,
        y: 0,
        width: 0,
        height: 1,
        body: "note".into(),
    };
    assert!(matches!(
        client.create_note(1, &bad_note, auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.update_note(1, &bad_note, auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.delete_note(0, auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.revert_note(1, 0, auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.pools(
            &PoolQuery {
                ids: Some(vec![]),
                ..Default::default()
            },
            None
        ),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.pools(
            &PoolQuery {
                page: Page::Before(0),
                ..Default::default()
            },
            None
        ),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.create_pool(
            &PoolDraft {
                name: " ".into(),
                description: String::new(),
                category: None,
                is_locked: None,
            },
            auth
        ),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.update_pool(1, &PoolUpdate::default(), auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.post_flags(
            &PostFlagQuery {
                post_id: Some(0),
                ..Default::default()
            },
            None
        ),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.create_post_flag(
            &PostFlagDraft {
                post_id: 1,
                reason_name: " ".into(),
                parent_id: None,
                note: None,
            },
            auth
        ),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.vote(1, 0, false, auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.delete_vote(0, auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.comment(0, None),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.update_comment(1, " ", auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.delete_comment(0, auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.vote_comment(1, 0, false, auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.delete_comment_vote(0, auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.user(" ", None),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.favorites(None, 1, 1, None),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.favorites(Some(0), 1, 1, None),
        Err(Error::RequestRejected)
    ));

    let mut upload = UploadDraft {
        tags: "fluffy".into(),
        source: String::new(),
        rating: "s".into(),
        description: None,
        parent_id: None,
        referer_url: None,
        md5_confirmation: None,
        as_pending: None,
        locked_rating: None,
        locked_tags: None,
    };
    assert!(matches!(
        client.upload_from_url(&upload, " ", auth),
        Err(Error::RequestRejected)
    ));
    upload.tags = " ".into();
    assert!(matches!(
        client.upload_from_url(&upload, "https://example.com/a.png", auth),
        Err(Error::RequestRejected)
    ));
    upload.tags = "fluffy".into();
    upload.rating = "x".into();
    assert!(matches!(
        client.upload_from_url(&upload, "https://example.com/a.png", auth),
        Err(Error::RequestRejected)
    ));
    upload.rating = "s".into();
    upload.parent_id = Some(0);
    assert!(matches!(
        client.upload_file(&upload, std::path::Path::new("missing.file"), auth),
        Err(Error::RequestRejected)
    ));
    upload.parent_id = None;
    assert!(matches!(
        client.upload_file(
            &upload,
            std::path::Path::new("exyz-missing-upload-file.bin"),
            auth
        ),
        Err(Error::Io(_))
    ));
    assert!(matches!(
        client.update_post(1, &PostUpdate::default(), auth),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.update_post(
            1,
            &PostUpdate {
                rating: Some("x".into()),
                ..Default::default()
            },
            auth
        ),
        Err(Error::RequestRejected)
    ));
    assert!(matches!(
        client.update_post(
            1,
            &PostUpdate {
                old_rating: Some("x".into()),
                ..Default::default()
            },
            auth
        ),
        Err(Error::RequestRejected)
    ));
}

#[cfg(feature = "blocking")]
#[test]
fn client_rejects_bad_user_agent() {
    assert!(matches!(Client::new(""), Err(Error::InvalidUserAgent)));
    assert!(matches!(Client::new("   "), Err(Error::InvalidUserAgent)));
    assert!(matches!(
        Client::new("bad\nagent"),
        Err(Error::InvalidUserAgent)
    ));
    assert!(Client::new("exyz-e621-tests/1.0 (offline unit test)").is_ok());
}
