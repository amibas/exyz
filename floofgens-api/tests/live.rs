use floofgens_api::{AsyncClient, PoolQuery, PopularScale, PostPage, TagQuery};

#[tokio::test]
#[ignore = "requires live access to floofgens.net"]
async fn public_endpoints() -> Result<(), floofgens_api::AsyncError> {
    let client = AsyncClient::new("Exyz/0.15.0 (public API integration check)")?;

    let posts = client.search("rating:s", 1, 5, None).await?;
    assert!(!posts.is_empty() && posts.iter().all(|post| post.rating == "s"));
    let first = &posts[0];
    assert_eq!(client.post(first.id, None).await?.id, first.id);

    let first_page = client
        .search_page("rating:s", PostPage::First, 2, None)
        .await?;
    let cursor = first_page[0].id;
    let older = client
        .search_page("rating:s", PostPage::Before(cursor), 2, None)
        .await?;
    assert!(!older.is_empty() && older.iter().all(|post| post.id < cursor));
    let newer = client
        .search_page("rating:s", PostPage::After(older[0].id), 2, None)
        .await?;
    assert!(!newer.is_empty() && newer.iter().all(|post| post.id > older[0].id));

    // Safe popular uses the canonical /popular.json endpoint with server-side safe mode.
    let popular = client
        .popular("2026-12-25", PopularScale::Day, true, None)
        .await?;
    assert!(popular.iter().all(|post| post.rating == "s"));

    let pools = client
        .pools(
            &PoolQuery {
                limit: Some(1),
                ..Default::default()
            },
            None,
        )
        .await?;
    assert!(!pools.is_empty());
    assert_eq!(client.pool(pools[0].id, None).await?.id, pools[0].id);

    let notes = client.notes(first.id, None).await?;
    assert!(notes.iter().all(|note| note.post_id == first.id));

    let comments = client.comments(first.id, 1, 5, None).await?;
    assert!(comments.iter().all(|comment| comment.post_id == first.id));

    // Tag and artist suggestions work for short prefixes and cap at 20 items.
    let tags = client
        .tags(
            &TagQuery {
                name_matches: Some("can*".into()),
                limit: Some(5),
                ..Default::default()
            },
            None,
        )
        .await?;
    assert!(!tags.is_empty());
    assert!(client.suggestions("a", 20, None).await?.len() <= 20);
    assert!(client.artist_suggestions("a", 20, None).await?.len() <= 20);

    if let Some(tag) = first.tags.iter().flat_map(|(_, tags)| tags).next() {
        let counts = client.tag_counts(&[tag.clone()]).await?;
        assert!(counts.get(tag).is_some_and(|count| *count > 0));
    }

    Ok(())
}
