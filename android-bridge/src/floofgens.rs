use std::collections::HashMap;

use floofgens_api::{
    AsyncClient, AsyncError, Auth, Comment, ImageMedia, Note, Pool, PoolQuery, PopularScale, Post,
    PostPage, PostTags, VideoMedia, VideoRendition,
};
use serde_json::Value;

use crate::adapter::{
    Auth as Credentials, SiteAdapter, SiteResult, COMMENT_LIMIT, SUGGESTION_LIMIT,
};
use crate::blep::{
    clamp_i64, clamp_u32, clamp_u64, is_video_ext, non_empty, sample_dimension, sample_height,
    video_source,
};
use crate::wire::{
    BridgeError, ErrorCode, PoolCategory, PoolOrder, PoolSearch, Scale, WireAccountSettings,
    WireComment, WireIdentity, WireNote, WirePool, WirePost, WireVideoSource,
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
    ) -> SiteResult<Vec<WirePost>> {
        Ok(self
            .0
            .favorites(page, limit, floofgens_auth(auth))
            .await?
            .into_iter()
            .filter(|post| !safe_only || post.rating == "s")
            .map(Into::into)
            .collect())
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

fn video_url(video: Option<&VideoMedia>, original_url: &str, ext: &str) -> String {
    if let Some(video) = video {
        if let Some(url) = video
            .variants
            .get("mp4")
            .and_then(|variant| non_empty(variant.url.as_deref()))
        {
            return url.to_owned();
        }
        for key in ["720p", "480p"] {
            if let Some(url) = video
                .samples
                .get(key)
                .and_then(|sample| non_empty(sample.url.as_deref()))
            {
                return url.to_owned();
            }
        }
        if let Some(url) = video
            .original
            .as_ref()
            .and_then(|original| non_empty(original.url.as_deref()))
        {
            return url.to_owned();
        }
    }
    if is_video_ext(ext) && !original_url.is_empty() {
        return original_url.to_owned();
    }
    String::new()
}

fn video_sources(
    video: Option<&VideoMedia>,
    original_url: &str,
    ext: &str,
    original_width: u32,
    original_height: u32,
    original_size: Option<u64>,
) -> Vec<WireVideoSource> {
    let original_variant: Option<&VideoRendition> = video.and_then(|video| video.original.as_ref());
    let mut result = Vec::new();
    if is_video_ext(ext) || original_variant.is_some() {
        let url = original_variant
            .and_then(|variant| non_empty(variant.url.as_deref()))
            .map(str::to_owned)
            .or_else(|| non_empty(Some(original_url)).map(str::to_owned));
        if let Some(url) = url.as_deref() {
            let width = original_variant
                .and_then(|variant| variant.width)
                .unwrap_or(original_width);
            let height = original_variant
                .and_then(|variant| variant.height)
                .unwrap_or(original_height);
            let codec = original_variant
                .and_then(|variant| variant.codec.as_deref())
                .or_else(|| (!ext.is_empty()).then_some(ext));
            let size = original_variant
                .and_then(|variant| variant.size)
                .or(original_size);
            result.push(video_source(
                "original",
                url,
                Some(width),
                Some(height),
                codec,
                size,
            ));
        }
    }
    let Some(video) = video else {
        return result;
    };
    for (kind, variant) in &video.variants {
        let Some(url) = non_empty(variant.url.as_deref()) else {
            continue;
        };
        result.push(video_source(
            kind,
            url,
            variant.width,
            variant.height,
            variant.codec.as_deref(),
            variant.size,
        ));
    }
    let mut samples: Vec<_> = video.samples.iter().collect();
    samples.sort_by(|(a_key, a), (b_key, b)| {
        let a_height = a
            .height
            .map(u64::from)
            .unwrap_or_else(|| sample_height(a_key));
        let b_height = b
            .height
            .map(u64::from)
            .unwrap_or_else(|| sample_height(b_key));
        b_height.cmp(&a_height).then_with(|| a_key.cmp(b_key))
    });
    for (kind, sample) in samples {
        let Some(url) = non_empty(sample.url.as_deref()) else {
            continue;
        };
        result.push(video_source(
            kind,
            url,
            sample.width.or_else(|| sample_dimension(kind)),
            sample.height.or_else(|| sample_dimension(kind)),
            sample.codec.as_deref(),
            sample.size,
        ));
    }
    result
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
        let video = video_url(files.video.as_ref(), &original_url, &ext);
        let video_sources = video_sources(
            files.video.as_ref(),
            &original_url,
            &ext,
            files.original.width,
            files.original.height,
            files.meta.size,
        );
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
            favorites: clamp_u64(stats.fav_count),
            rating,
            artists,
            tags,
            tag_groups,
            description: description.unwrap_or_default(),
            favorited: stats.is_favorited,
            pool_ids: pools,
            parent_id: relationships.parent_id,
            child_ids: relationships.children,
            has_notes: has.notes,
        }
    }
}
