#[cfg(feature = "blocking")]
use e621_api::{Client, NoteQuery, Page, PoolQuery, PostFlagQuery, TagQuery, TagRelationQuery};

#[cfg(all(feature = "async", not(feature = "test-loopback")))]
#[test]
fn production_client_requires_https_even_on_loopback() {
    assert!(matches!(
        e621_api::AsyncClient::with_base_url(
            "e621-api/1.0 (transport test)",
            "http://127.0.0.1:8080"
        ),
        Err(e621_api::Error::InvalidBaseUrl),
    ));
}

#[cfg(all(feature = "async", feature = "test-loopback"))]
#[test]
fn downstream_test_feature_only_allows_ipv4_loopback_http() {
    let user_agent = "e621-api/1.0 (transport test)";
    assert!(e621_api::AsyncClient::with_base_url(user_agent, "http://127.0.0.1:8080").is_ok());
    assert!(matches!(
        e621_api::AsyncClient::with_base_url(user_agent, "http://example.com:8080"),
        Err(e621_api::Error::InvalidBaseUrl),
    ));
}

#[cfg(feature = "blocking")]
#[test]
#[ignore = "requires live access to e621.net"]
fn public_endpoints() -> Result<(), e621_api::Error> {
    let client = Client::new("Exyz/0.4.0 (e621 public integration check)")?;
    let posts = client.search_page("rating:s", Page::First, 1, None)?;
    assert_eq!(posts.len(), 1);
    let tags = client.tags(
        &TagQuery {
            name_matches: Some("anthro*".into()),
            limit: Some(5),
            ..Default::default()
        },
        None,
    )?;
    assert!(!tags.is_empty());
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
    let _ = client.favorites(Some(1), 1, 1, None)?;
    assert_eq!(client.user("1", None)?.id, 1);
    Ok(())
}
