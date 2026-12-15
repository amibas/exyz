use blep_api::{Auth, Client, Error, PopularScale};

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
#[ignore = "requires live access to blep.art"]
fn public_endpoints() -> Result<(), Error> {
    let client = Client::new("Exyz/0.1.0 (public API integration check)")?;
    let posts = client.search("rating:s", 1, 5, None)?;
    assert!(!posts.is_empty() && posts.iter().all(|post| post.rating == "s"));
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
