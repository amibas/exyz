use std::collections::HashMap;

use floofgens_api::{
    AsyncClient, AsyncError, Auth, Comment, ImageMedia, Note, Pool, PoolQuery, PopularScale, Post,
    PostPage, PostTags,
};
use serde_json::Value;

use crate::adapter::{
    Auth as Credentials, SiteAdapter, SiteResult, COMMENT_LIMIT, SUGGESTION_LIMIT,
};
use crate::media::{clamp_i64, clamp_u32, clamp_u64, non_empty, video_media, Rendition};
use crate::wire::{
    BridgeError, ErrorCode, PoolCategory, PoolOrder, PoolSearch, Scale, WireAccountSettings,
    WireComment, WireFavorites, WireIdentity, WireNote, WirePool, WirePost, WireUserProfile,
    WireVote,
};

pub(crate) struct FloofgensAdapter(pub AsyncClient);

impl SiteAdapter for FloofgensAdapter {
    const SUPPORTS_AVATARS: bool = false;

    async fn search(
        &self,
        tags: &str,
        page: u32,
        limit: u32,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WirePost>> {
        Ok(self
            .0
            .search(tags, page, limit, auth.map(floofgens_auth))
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn popular(
        &self,
        scale: Scale,
        date: &str,
        safe_only: bool,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WirePost>> {
        let scale = match scale {
            Scale::Day => PopularScale::Day,
            Scale::Week => PopularScale::Week,
            Scale::Month => PopularScale::Month,
        };
        Ok(self
            .0
            .popular(date, scale, safe_only, auth.map(floofgens_auth))
            .await?
            .into_iter()
            .filter(|post| !safe_only || post.rating == "s")
            .map(Into::into)
            .collect())
    }

    async fn tag_counts(&self, tags: &[String]) -> SiteResult<HashMap<String, u64>> {
        Ok(self.0.tag_counts(tags).await?)
    }

    async fn post(&self, id: u64, auth: Option<Credentials<'_>>) -> SiteResult<WirePost> {
        Ok(self.0.post(id, auth.map(floofgens_auth)).await?.into())
    }

    async fn post_vote(
        &self,
        id: u64,
        direction: i8,
        auth: Credentials<'_>,
    ) -> SiteResult<WireVote> {
        let result = self
            .0
            .vote(id, direction, true, floofgens_auth(auth))
            .await?;
        Ok(WireVote {
            score: clamp_i64(result.score),
            direction: result.our_score,
        })
    }

    async fn delete_post_vote(&self, id: u64, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self.0.delete_vote(id, floofgens_auth(auth)).await?)
    }

    async fn notes(
        &self,
        post_id: u64,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WireNote>> {
        Ok(self
            .0
            .notes(post_id, auth.map(floofgens_auth))
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn pools(
        &self,
        query: PoolSearch,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WirePool>> {
        let query = PoolQuery {
            name_matches: query.name_matches,
            description_matches: query.description_matches,
            category: query.category.map(|category| match category {
                PoolCategory::Series => floofgens_api::PoolCategory::Series,
                PoolCategory::Collection => floofgens_api::PoolCategory::Collection,
            }),
            order: query.order.map(|order| match order {
                PoolOrder::Name => floofgens_api::PoolOrder::Name,
                PoolOrder::CreatedAt => floofgens_api::PoolOrder::CreatedAt,
                PoolOrder::UpdatedAt => floofgens_api::PoolOrder::UpdatedAt,
                PoolOrder::PostCount => floofgens_api::PoolOrder::PostCount,
            }),
            page: PostPage::Number(query.page),
            limit: Some(query.limit),
            ..Default::default()
        };
        Ok(self
            .0
            .pools(&query, auth.map(floofgens_auth))
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn pool(&self, id: u64, auth: Option<Credentials<'_>>) -> SiteResult<WirePool> {
        Ok(self.0.pool(id, auth.map(floofgens_auth)).await?.into())
    }

    async fn user_profile(
        &self,
        id: u64,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<WireUserProfile> {
        let user = self.0.user(id, auth.map(floofgens_auth)).await?;
        Ok(WireUserProfile {
            id: user.id,
            name: user.name,
            created_at: user.created_at,
            is_banned: user.is_banned,
            avatar_id: None,
            profile_about: user.profile_about.unwrap_or_default(),
            profile_artinfo: user.profile_artinfo.unwrap_or_default(),
            post_upload_count: user.post_upload_count,
            comment_count: user.comment_count,
            favorite_count: user.favorite_count,
        })
    }

    async fn comments(
        &self,
        post_id: u64,
        page: u32,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WireComment>> {
        Ok(self
            .0
            .comments(post_id, page, COMMENT_LIMIT, auth.map(floofgens_auth))
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn comment(&self, id: u64, auth: Option<Credentials<'_>>) -> SiteResult<WireComment> {
        Ok(self.0.comment(id, auth.map(floofgens_auth)).await?.into())
    }

    async fn hide_comment(&self, id: u64, auth: Credentials<'_>) -> SiteResult<WireComment> {
        Ok(self.0.hide_comment(id, floofgens_auth(auth)).await?.into())
    }

    async fn comment_vote(
        &self,
        id: u64,
        direction: i8,
        auth: Credentials<'_>,
    ) -> SiteResult<WireVote> {
        let result = self
            .0
            .vote_comment(id, direction, true, floofgens_auth(auth))
            .await?;
        Ok(WireVote {
            score: crate::media::clamp_i64(result.score),
            direction: result.our_score,
        })
    }

    async fn delete_comment_vote(&self, id: u64, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self.0.delete_comment_vote(id, floofgens_auth(auth)).await?)
    }

    async fn update_comment(&self, id: u64, body: &str, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self
            .0
            .update_comment(id, body, floofgens_auth(auth))
            .await?)
    }

    async fn create_comment(
        &self,
        post_id: u64,
        body: &str,
        auth: Credentials<'_>,
    ) -> SiteResult<WireComment> {
        Ok(self
            .0
            .create_comment(post_id, body, floofgens_auth(auth))
            .await?
            .into())
    }

    async fn suggestions(&self, prefix: &str) -> SiteResult<Vec<String>> {
        Ok(self
            .0
            .suggestions(prefix, SUGGESTION_LIMIT, None)
            .await?
            .into_iter()
            .map(|tag| tag.name)
            .collect())
    }

    async fn artist_suggestions(
        &self,
        prefix: &str,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<String>> {
        Ok(self
            .0
            .artist_suggestions(prefix, SUGGESTION_LIMIT, auth.map(floofgens_auth))
            .await?
            .into_iter()
            .map(|tag| tag.name)
            .collect())
    }

    async fn settings(&self, auth: Credentials<'_>) -> SiteResult<WireAccountSettings> {
        Ok(self.0.settings(floofgens_auth(auth)).await?.into())
    }

    async fn save_settings(
        &self,
        id: u64,
        changes: Value,
        auth: Credentials<'_>,
    ) -> SiteResult<WireAccountSettings> {
        Ok(self
            .0
            .update_settings(id, &changes, floofgens_auth(auth))
            .await?
            .into())
    }

    async fn verify(&self, auth: Credentials<'_>) -> SiteResult<WireIdentity> {
        let account = self.0.verify(floofgens_auth(auth)).await?;
        Ok(WireIdentity {
            id: account.id,
            name: account.name,
        })
    }

    async fn favorites(
        &self,
        page: u32,
        limit: u32,
        safe_only: bool,
        auth: Credentials<'_>,
    ) -> SiteResult<WireFavorites> {
        let page = self
            .0
            .favorites(None, page, limit, Some(floofgens_auth(auth)))
            .await?;
        let raw_count = page.len();
        let posts = page
            .into_iter()
            .filter(|post| !safe_only || post.rating == "s")
            .map(Into::into)
            .collect();
        Ok(WireFavorites { posts, raw_count })
    }

    async fn public_favorites(
        &self,
        owner_id: u64,
        page: u32,
        limit: u32,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<WireFavorites> {
        let posts = self
            .0
            .favorites(Some(owner_id), page, limit, auth.map(floofgens_auth))
            .await?;
        Ok(WireFavorites::new(
            posts.into_iter().map(Into::into).collect(),
        ))
    }

    async fn set_favorite(&self, id: u64, enabled: bool, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self
            .0
            .set_favorite(id, enabled, floofgens_auth(auth))
            .await?)
    }
}

impl From<AsyncError> for BridgeError {
    fn from(error: AsyncError) -> Self {
        if let Some(status) = error.status() {
            return Self::http(status, error.retry_after());
        }
        match error {
            AsyncError::Invalid | AsyncError::Rejected => ErrorCode::BadRequest,
            AsyncError::Decode(_) => ErrorCode::Decode,
            _ => ErrorCode::Network,
        }
        .into()
    }
}

impl From<Pool> for WirePool {
    fn from(value: Pool) -> Self {
        Self {
            id: value.id,
            name: value.name,
            description: value.description,
            category: value.category,
            is_active: value.is_active,
            post_count: value.post_count,
            post_ids: value.post_ids,
            created_at: value.created_at,
            updated_at: value.updated_at,
            creator_name: value.creator_name,
            creator_id: value.creator_id,
        }
    }
}

impl From<Note> for WireNote {
    fn from(value: Note) -> Self {
        Self {
            id: value.id,
            post_id: value.post_id,
            x: value.x,
            y: value.y,
            width: value.width,
            height: value.height,
            is_active: value.is_active,
            body: value.body,
            creator_name: value.creator_name,
            creator_id: value.creator_id,
            created_at: value.created_at,
            updated_at: value.updated_at,
            version: value.version,
        }
    }
}

impl From<floofgens_api::AccountSettings> for WireAccountSettings {
    fn from(value: floofgens_api::AccountSettings) -> Self {
        Self {
            id: value.id,
            name: value.name,
            avatar_id: value.avatar_id,
            profile_about: value.profile_about,
            profile_artinfo: value.profile_artinfo,
            blacklisted_tags: value.blacklisted_tags,
            blacklist_users: value.blacklist_users,
            enable_safe_mode: value.enable_safe_mode,
            comment_threshold: value.comment_threshold,
            hide_comments: value.hide_comments,
            description_collapsed_initially: value.description_collapsed_initially,
            show_post_statistics: value.show_post_statistics,
        }
    }
}

impl From<Comment> for WireComment {
    fn from(comment: Comment) -> Self {
        Self {
            id: comment.id,
            post_id: comment.post_id,
            creator_id: comment.creator_id,
            creator_name: comment.creator_name,
            created_at: comment.created_at,
            score: clamp_i64(comment.score),
            is_hidden: comment.is_hidden,
            body: comment.body.unwrap_or_default(),
            updated_at: comment.updated_at,
            updater_id: comment.updater_id,
            updater_name: comment.updater_name,
            do_not_bump_post: comment.do_not_bump_post,
            is_sticky: comment.is_sticky,
            warning_type: comment.warning_type,
            warning_user_id: comment.warning_user_id,
            vote: comment.vote,
        }
    }
}

fn floofgens_auth((username, api_key): Credentials<'_>) -> Auth<'_> {
    Auth { username, api_key }
}

fn media_url(media: &ImageMedia) -> String {
    non_empty(media.webp.as_deref())
        .or_else(|| non_empty(media.jpg.as_deref()))
        .unwrap_or("")
        .to_owned()
}

fn rendition(value: &floofgens_api::VideoRendition) -> Rendition<'_> {
    Rendition {
        url: value.url.as_deref(),
        width: value.width,
        height: value.height,
        codec: value.codec.as_deref(),
        size: value.size,
    }
}

fn flatten_tags(tags: &PostTags) -> (Vec<String>, Vec<(String, usize)>) {
    let mut names = Vec::new();
    let mut groups = Vec::new();
    for (category, list) in tags.iter() {
        let start = names.len();
        names.extend(list.iter().filter(|tag| !tag.is_empty()).cloned());
        if names.len() > start {
            groups.push((category.to_owned(), names.len() - start));
        }
    }
    (names, groups)
}

impl From<Post> for WirePost {
    fn from(post: Post) -> Self {
        let Post {
            id,
            files,
            uploader_id,
            uploader_name,
            stats,
            has,
            relationships,
            pools,
            rating,
            description,
            sources,
            tags,
            ..
        } = post;
        let ext = files.meta.ext;
        let original_url = non_empty(files.original.url.as_deref())
            .unwrap_or_default()
            .to_owned();
        let preview_url = media_url(&files.preview);
        // Floofgens always populates `sample` (falling back to the original URL when
        // `has_sample` is false), so it can be used as-is.
        let sample_url = media_url(&files.sample);
        let (video, video_sources) = video_media(
            Rendition {
                url: Some(&original_url),
                width: Some(files.original.width),
                height: Some(files.original.height),
                codec: non_empty(Some(&ext)),
                size: files.meta.size,
            },
            files
                .video
                .as_ref()
                .and_then(|v| v.original.as_ref())
                .map(rendition),
            files
                .video
                .iter()
                .flat_map(|video| &video.variants)
                .map(|(key, value)| (key.as_str(), rendition(value))),
            files
                .video
                .iter()
                .flat_map(|video| &video.samples)
                .map(|(key, value)| (key.as_str(), rendition(value))),
        );
        // The detail and offline views render HTTP(S) links in rich descriptions.
        let mut description = description.unwrap_or_default();
        for source in sources {
            let url = source.trim();
            if (url.starts_with("https://") || url.starts_with("http://"))
                && !url.contains(char::is_whitespace)
            {
                if !description.is_empty() {
                    description.push('\n');
                }
                description.push_str(url);
            }
        }
        let artists = tags
            .artist
            .iter()
            .filter(|tag| !tag.is_empty())
            .cloned()
            .collect();
        let (tags, tag_groups) = flatten_tags(&tags);
        WirePost {
            id,
            uploader_id: uploader_id.unwrap_or_default(),
            uploader_name: uploader_name.unwrap_or_default(),
            preview: preview_url,
            sample: sample_url,
            original: original_url,
            video,
            video_sources,
            ext,
            width: clamp_u32(files.original.width),
            height: clamp_u32(files.original.height),
            score: clamp_i64(stats.score.total),
            vote: stats.vote,
            favorites: clamp_u64(stats.fav_count),
            rating,
            artists,
            tags,
            tag_groups,
            description,
            favorited: stats.is_favorited,
            pool_ids: pools,
            parent_id: relationships.parent_id,
            child_ids: relationships.children,
            has_notes: has.notes,
        }
    }
}
