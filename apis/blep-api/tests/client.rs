#![cfg(feature = "blocking")]

use blep_api::{
    Auth, Client, Error, NoteEdit, NoteQuery, PoolDraft, PoolQuery, PoolUpdate, PopularScale,
    PostFlagDraft, PostFlagQuery, PostPage, PostUpdate, TagOrder, TagQuery, TagRelationQuery,
    UploadDraft,
};

#[test]
fn rejects_empty_identity_or_comment_before_sending() {
    assert!(matches!(Client::new(" "), Err(Error::Invalid)));
    let client = Client::new("Exyz/0.1.0 (integration check)").unwrap();
    let empty = Auth {
        username: "",
        api_key: "",
    };
    assert!(matches!(
        client.set_favorite(1, true, empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.create_comment(1, "\n", empty),
        Err(Error::Invalid)
    ));
}

#[test]
fn rejects_invalid_pagination_and_favorites_targets() {
    let client = Client::new("Exyz/0.3.0 (integration check)").unwrap();
    for page in [PostPage::Before(0), PostPage::After(0)] {
        assert!(matches!(
            client.search_page("rating:s", page, 1, None),
            Err(Error::Invalid)
        ));
        assert!(matches!(
            client.tags(
                &TagQuery {
                    page,
                    ..Default::default()
                },
                None
            ),
            Err(Error::Invalid)
        ));
        assert!(matches!(
            client.tag_aliases(
                &TagRelationQuery {
                    page,
                    ..Default::default()
                },
                None
            ),
            Err(Error::Invalid)
        ));
    }
    for user_id in [None, Some(0)] {
        assert!(matches!(
            client.favorites(user_id, 1, 1, None),
            Err(Error::Invalid)
        ));
    }
    let blank_key = Auth {
        username: "blep-user",
        api_key: " ",
    };
    assert!(matches!(
        client.favorites(None, 1, 1, Some(blank_key)),
        Err(Error::Invalid)
    ));
}

#[test]
fn validates_metadata_and_write_parameters_before_sending() {
    let client = Client::new("Exyz/0.3.0 (validation check)").unwrap();
    let empty = Auth {
        username: "",
        api_key: "",
    };
    assert!(matches!(
        client.notes(
            &NoteQuery {
                post_id: Some(0),
                ..Default::default()
            },
            None
        ),
        Err(Error::Invalid)
    ));
    let bad_note = NoteEdit {
        x: 0,
        y: 0,
        width: 0,
        height: 1,
        body: "note".into(),
    };
    assert!(matches!(
        client.create_note(1, &bad_note, empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.update_note(1, &bad_note, empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(client.delete_note(0, empty), Err(Error::Invalid)));
    assert!(matches!(
        client.revert_note(1, 0, empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.pools(
            &PoolQuery {
                ids: Some(vec![]),
                ..Default::default()
            },
            None
        ),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.create_pool(
            &PoolDraft {
                name: " ".into(),
                description: String::new(),
                category: None,
                is_locked: None,
            },
            empty
        ),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.update_pool(1, &PoolUpdate::default(), empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.vote(1, 0, false, empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(client.delete_vote(0, empty), Err(Error::Invalid)));
    assert!(matches!(
        client.update_post(1, &PostUpdate::default(), empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.update_post(
            1,
            &PostUpdate {
                rating: Some("x".into()),
                ..Default::default()
            },
            empty
        ),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.update_post(
            1,
            &PostUpdate {
                old_rating: Some("x".into()),
                ..Default::default()
            },
            empty
        ),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.post_flags(
            &PostFlagQuery {
                post_id: Some(0),
                ..Default::default()
            },
            None
        ),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.post_flags(
            &PostFlagQuery {
                page: PostPage::Before(0),
                ..Default::default()
            },
            None
        ),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.create_post_flag(
            &PostFlagDraft {
                post_id: 1,
                reason_name: " ".into(),
                parent_id: None,
            },
            empty
        ),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.create_post_flag(
            &PostFlagDraft {
                post_id: 1,
                reason_name: "inferior".into(),
                parent_id: Some(0),
            },
            empty
        ),
        Err(Error::Invalid)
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
    };
    assert!(matches!(
        client.upload_from_url(&upload, " ", empty),
        Err(Error::Invalid)
    ));
    upload.tags = " ".into();
    assert!(matches!(
        client.upload_from_url(&upload, "https://example.com/file.png", empty),
        Err(Error::Invalid)
    ));
    upload.tags = "fluffy".into();
    upload.rating = "x".into();
    assert!(matches!(
        client.upload_from_url(&upload, "https://example.com/file.png", empty),
        Err(Error::Invalid)
    ));
    upload.rating = "s".into();
    upload.parent_id = Some(0);
    assert!(matches!(
        client.upload_file(&upload, std::path::Path::new("missing.file"), empty),
        Err(Error::Invalid)
    ));
    upload.parent_id = None;
    assert!(matches!(
        client.upload_file(
            &upload,
            std::path::Path::new("exyz-missing-upload-file.bin"),
            empty
        ),
        Err(Error::Io(_))
    ));
    assert!(matches!(client.comment(0, None), Err(Error::Invalid)));
    assert!(matches!(
        client.update_comment(1, " ", empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.delete_comment(0, empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.vote_comment(1, 0, false, empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(
        client.delete_comment_vote(0, empty),
        Err(Error::Invalid)
    ));
    assert!(matches!(client.user(" ", None), Err(Error::Invalid)));
}

#[test]
fn synchronous_error_enum_remains_exhaustive() {
    let error = match Client::new("") {
        Err(error) => error,
        Ok(_) => panic!("empty user agent was accepted"),
    };
    match error {
        Error::Invalid
        | Error::Status(_)
        | Error::AuthenticationFailed
        | Error::Rejected
        | Error::Decode(_)
        | Error::Network(_)
        | Error::Io(_)
        | Error::UploadRejected { .. } => {}
    }
}

#[test]
#[ignore = "requires live access to blep.art"]
fn public_endpoints() -> Result<(), Error> {
    let client = Client::new("Exyz/0.4.0 (public API integration check)")?;
    let posts = client.search("rating:s", 1, 5, None)?;
    assert!(!posts.is_empty() && posts.iter().all(|post| post.rating == "s"));
    let first = client.search_page("rating:s", PostPage::First, 2, None)?;
    let cursor = first[0].id;
    let older = client.search_page("rating:s", PostPage::Before(cursor), 2, None)?;
    assert!(!older.is_empty() && older.iter().all(|post| post.id < cursor));
    let newer = client.search_page("rating:s", PostPage::After(older[0].id), 2, None)?;
    assert!(!newer.is_empty() && newer.iter().all(|post| post.id > older[0].id));
    // A public Blep favorites list with multiple entries.
    let favorites = client.favorites(Some(1035), 1, 1, None)?;
    let next_favorite = client.favorites(Some(1035), 2, 1, None)?;
    assert_eq!(favorites.len(), 1);
    assert_eq!(next_favorite.len(), 1);
    assert_ne!(favorites[0].id, next_favorite[0].id);
    let detail = client.post(posts[0].id, None)?;
    assert_eq!(detail.id, posts[0].id);
    assert_eq!(detail.tags, posts[0].tags);
    assert!(client
        .suggestions("landsc", 10)?
        .iter()
        .any(|tag| tag.name == "landscape"));
    let tags = client.tags(
        &TagQuery {
            name_matches: Some("landsc*".into()),
            order: Some(TagOrder::Count),
            limit: Some(10),
            ..Default::default()
        },
        None,
    )?;
    assert!(tags.iter().any(|tag| tag.name == "landscape"));
    assert!(client
        .tags(
            &TagQuery {
                name_matches: Some("zzzzzznomatch*".into()),
                ..Default::default()
            },
            None
        )?
        .is_empty());
    assert!(!client
        .tag_aliases(
            &TagRelationQuery {
                limit: Some(1),
                ..Default::default()
            },
            None
        )?
        .is_empty());
    assert!(!client
        .tag_implications(
            &TagRelationQuery {
                limit: Some(1),
                ..Default::default()
            },
            None
        )?
        .is_empty());
    assert!(!client
        .notes(
            &NoteQuery {
                limit: Some(1),
                ..Default::default()
            },
            None
        )?
        .is_empty());
    assert!(!client
        .pools(
            &PoolQuery {
                limit: Some(1),
                ..Default::default()
            },
            None
        )?
        .is_empty());
    assert!(!client
        .post_flags(
            &PostFlagQuery {
                limit: Some(1),
                ..Default::default()
            },
            None
        )?
        .is_empty());
    let popular = client.popular("2026-12-12", PopularScale::Day, None)?;
    let post = popular
        .iter()
        .find(|post| post.comment_count > 0)
        .expect("archived post with comments");
    let comments = client.comments(post.id, 1, 5, None)?;
    assert!(!comments.is_empty() && comments.iter().all(|c| c.post_id == post.id));
    assert_eq!(client.comment(comments[0].id, None)?.id, comments[0].id);
    let uploader = post.uploader_id.expect("archived post uploader");
    assert_eq!(client.user(&uploader.to_string(), None)?.id, uploader);
    Ok(())
}
