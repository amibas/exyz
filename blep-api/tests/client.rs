use blep_api::{Auth, Client, Error, PopularScale, PostPage};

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
#[ignore = "requires live access to blep.art"]
fn public_endpoints() -> Result<(), Error> {
    let client = Client::new("Exyz/0.1.0 (public API integration check)")?;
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
    let popular = client.popular("2026-12-12", PopularScale::Day, None)?;
    let post = popular
        .iter()
        .find(|post| post.comment_count > 0)
        .expect("archived post with comments");
    let comments = client.comments(post.id, 1, 5, None)?;
    assert!(!comments.is_empty() && comments.iter().all(|c| c.post_id == post.id));
    Ok(())
}
