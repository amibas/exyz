use std::borrow::Cow;

use serde_json::Value;

use crate::adapter::{Auth, SiteAdapter, SiteResult};
use crate::wire::{ErrorCode, WireEnvelope, WireOp, WireValue};

pub(crate) enum Operation<'a> {
    Json(&'a str),
}

pub(crate) async fn dispatch<A: SiteAdapter>(
    adapter: &A,
    op: Operation<'_>,
    credentials: Auth<'_>,
) -> WireEnvelope {
    run(adapter, op, credentials).await.into()
}

fn parse_auth((username, key): Auth<'_>) -> SiteResult<Option<Auth<'_>>> {
    match (username.trim().is_empty(), key.trim().is_empty()) {
        (true, true) => Ok(None),
        (false, false) => Ok(Some((username, key))),
        _ => Err(ErrorCode::Auth.into()),
    }
}

fn positive<T: Default + PartialEq>(value: T) -> SiteResult<()> {
    if value == T::default() {
        return Err(ErrorCode::BadRequest.into());
    }
    Ok(())
}

fn check(valid: bool) -> SiteResult<()> {
    valid
        .then_some(())
        .ok_or_else(|| ErrorCode::BadRequest.into())
}

fn drop_blank(filter: &mut Option<String>) {
    if filter.as_ref().is_some_and(|value| value.trim().is_empty()) {
        *filter = None;
    }
}

fn comment_body(body: &str) -> SiteResult<Cow<'_, str>> {
    let normalized = if body.contains('\r') {
        let mut normalized = String::with_capacity(body.len());
        let mut chars = body.chars().peekable();
        while let Some(ch) = chars.next() {
            if ch == '\r' {
                if chars.peek() == Some(&'\n') {
                    chars.next();
                }
                normalized.push('\n');
            } else {
                normalized.push(ch);
            }
        }
        Cow::Owned(normalized)
    } else {
        Cow::Borrowed(body)
    };
    let trimmed = normalized.trim();
    check(!trimmed.is_empty() && trimmed.chars().count() <= 10_000)?;
    Ok(normalized)
}

async fn run<A: SiteAdapter>(
    adapter: &A,
    op: Operation<'_>,
    credentials: Auth<'_>,
) -> SiteResult<WireValue> {
    let auth = parse_auth(credentials)?;
    let required_auth = || auth.ok_or(ErrorCode::Auth);
    let Operation::Json(json) = op;
    let op: WireOp = serde_json::from_str(json).map_err(|_| ErrorCode::BadRequest)?;
    Ok(match op {
        WireOp::Search { tags, page, limit } => {
            positive(page)?;
            positive(limit)?;
            WireValue::Posts(adapter.search(&tags, page, limit, auth).await?)
        }
        WireOp::Popular {
            scale,
            date,
            safe_only,
        } => {
            check(!date.trim().is_empty())?;
            WireValue::Posts(adapter.popular(scale, &date, safe_only, auth).await?)
        }
        WireOp::AccountAvatar { safe_only } => {
            if !A::SUPPORTS_AVATARS {
                return Err(ErrorCode::Unsupported.into());
            }
            WireValue::Avatar(adapter.account_avatar(safe_only, required_auth()?).await?)
        }
        WireOp::AvatarPreviews { ids, safe_only } => {
            if !A::SUPPORTS_AVATARS {
                return Err(ErrorCode::Unsupported.into());
            }
            check(ids.len() <= 100 && !ids.contains(&0))?;
            WireValue::AvatarPreviews(adapter.avatar_previews(&ids, safe_only).await?)
        }
        WireOp::TagCounts { tags } => {
            check(tags.len() <= 100)?;
            WireValue::TagCounts(adapter.tag_counts(&tags).await?)
        }
        WireOp::Post { id } => {
            positive(id)?;
            WireValue::Post(adapter.post(id, auth).await?)
        }
        WireOp::PostVote { id, direction } => {
            positive(id)?;
            let auth = required_auth()?;
            match direction {
                -1 | 1 => WireValue::Vote(adapter.post_vote(id, direction, auth).await?),
                0 => {
                    adapter.delete_post_vote(id, auth).await?;
                    WireValue::Empty {}
                }
                _ => return Err(ErrorCode::BadRequest.into()),
            }
        }
        WireOp::Notes { post_id } => {
            positive(post_id)?;
            WireValue::Notes(adapter.notes(post_id, auth).await?)
        }
        WireOp::Pools(mut query) => {
            positive(query.page)?;
            positive(query.limit)?;
            drop_blank(&mut query.name_matches);
            drop_blank(&mut query.description_matches);
            WireValue::Pools(adapter.pools(query, auth).await?)
        }
        WireOp::Pool { id } => {
            positive(id)?;
            WireValue::Pool(adapter.pool(id, auth).await?)
        }
        WireOp::UserProfile { id } => {
            positive(id)?;
            let profile = adapter.user_profile(id, auth).await?;
            if profile.id != id || profile.name.trim().is_empty() {
                return Err(ErrorCode::Decode.into());
            }
            WireValue::UserProfile(profile)
        }
        WireOp::Comments { post_id, page } => {
            positive(post_id)?;
            positive(page)?;
            WireValue::Comments(adapter.comments(post_id, page, auth).await?)
        }
        WireOp::Comment { id } => {
            positive(id)?;
            WireValue::Comment(adapter.comment(id, auth).await?)
        }
        WireOp::HideComment { id } => {
            positive(id)?;
            let mut comment = adapter.hide_comment(id, required_auth()?).await?;
            if comment.id != id || comment.post_id == 0 || !comment.is_hidden {
                return Err(ErrorCode::Decode.into());
            }
            comment.body.clear();
            WireValue::Comment(comment)
        }
        WireOp::CommentVote { id, direction } => {
            positive(id)?;
            let auth = required_auth()?;
            match direction {
                -1 | 1 => WireValue::Vote(adapter.comment_vote(id, direction, auth).await?),
                0 => {
                    adapter.delete_comment_vote(id, auth).await?;
                    WireValue::Empty {}
                }
                _ => return Err(ErrorCode::BadRequest.into()),
            }
        }
        WireOp::UpdateComment { id, body } => {
            positive(id)?;
            let body = comment_body(&body)?;
            adapter
                .update_comment(id, body.trim(), required_auth()?)
                .await?;
            WireValue::Empty {}
        }
        WireOp::CreateComment { post_id, body } => {
            positive(post_id)?;
            let normalized = comment_body(&body)?;
            let body = normalized.trim();
            WireValue::Comment(
                adapter
                    .create_comment(post_id, body, required_auth()?)
                    .await?,
            )
        }
        WireOp::Suggestions { prefix } => {
            WireValue::Suggestions(adapter.suggestions(&prefix).await?)
        }
        WireOp::ArtistSuggestions { prefix } => {
            let normalized = prefix
                .split_whitespace()
                .collect::<Vec<_>>()
                .join("_")
                .to_lowercase();
            let normalized = normalized.trim_matches('*');
            let names = if normalized.is_empty() {
                Vec::new()
            } else {
                adapter.artist_suggestions(normalized, auth).await?
            };
            WireValue::Suggestions(names)
        }
        WireOp::Settings => WireValue::Settings(adapter.settings(required_auth()?).await?),
        WireOp::SaveSettings { id, changes } => {
            positive(id)?;
            WireValue::Settings(
                adapter
                    .save_settings(id, Value::Object(changes), required_auth()?)
                    .await?,
            )
        }
        WireOp::Verify => WireValue::Identity(adapter.verify(required_auth()?).await?),
        WireOp::Favorites {
            page,
            limit,
            safe_only,
        } => {
            positive(page)?;
            positive(limit)?;
            WireValue::Favorites(
                adapter
                    .favorites(page, limit, safe_only, required_auth()?)
                    .await?,
            )
        }
        WireOp::PublicFavorites {
            owner_id,
            page,
            limit,
        } => {
            positive(owner_id)?;
            positive(page)?;
            positive(limit)?;
            WireValue::Favorites(
                adapter
                    .public_favorites(owner_id, page, limit, auth)
                    .await?,
            )
        }
        WireOp::SetFavorite { id, enabled } => {
            positive(id)?;
            adapter.set_favorite(id, enabled, required_auth()?).await?;
            WireValue::Empty {}
        }
    })
}
