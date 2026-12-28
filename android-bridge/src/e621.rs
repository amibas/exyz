use e621_api::{
    AsyncClient, AsyncError, NoteQuery, Page, PoolQuery, PopularScale, TagCategory, TagOrder,
    TagQuery,
};
use std::collections::HashMap;

use serde_json::Value;

use crate::adapter::{
    Auth as Credentials, SiteAdapter, SiteResult, COMMENT_LIMIT, NOTE_LIMIT, SUGGESTION_LIMIT,
};
use crate::wire::{
    BridgeError, ErrorCode, PoolCategory, PoolOrder, PoolSearch, Scale, WireAccountSettings,
    WireComment, WireFavorites, WireIdentity, WireNote, WirePool, WirePost, WireUserProfile,
    WireVideoSource, WireVote,
};

pub(crate) struct E621Adapter(pub AsyncClient);

impl SiteAdapter for E621Adapter {
    const SUPPORTS_AVATARS: bool = true;

    async fn search(
        &self,
        tags: &str,
        page: u32,
        limit: u32,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WirePost>> {
        Ok(self
            .0
            .search(tags, page, limit, auth)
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
            .popular(date, scale, safe_only, auth)
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn account_avatar(
        &self,
        safe_only: bool,
        auth: Credentials<'_>,
    ) -> SiteResult<Option<String>> {
        Ok(self.0.account_avatar(auth, safe_only).await?)
    }

    async fn avatar_previews(
        &self,
        ids: &[u64],
        safe_only: bool,
    ) -> SiteResult<HashMap<u64, String>> {
        Ok(self.0.avatar_previews(ids, safe_only).await?)
    }

    async fn tag_counts(&self, tags: &[String]) -> SiteResult<HashMap<String, u64>> {
        Ok(self.0.tag_counts(tags).await?)
    }

    async fn post(&self, id: u64, auth: Option<Credentials<'_>>) -> SiteResult<WirePost> {
        Ok(self.0.post(id, auth).await?.into())
    }

    async fn post_vote(
        &self,
        id: u64,
        direction: i8,
        auth: Credentials<'_>,
    ) -> SiteResult<WireVote> {
        let result = self.0.vote(id, direction, true, auth).await?;
        Ok(WireVote {
            score: crate::media::clamp_i64(result.score),
            direction: result.our_score,
        })
    }

    async fn delete_post_vote(&self, id: u64, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self.0.delete_vote(id, auth).await?)
    }

    async fn notes(
        &self,
        post_id: u64,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WireNote>> {
        let query = NoteQuery {
            post_id: Some(post_id),
            is_active: Some(true),
            limit: Some(NOTE_LIMIT),
            ..Default::default()
        };
        Ok(self
            .0
            .notes(&query, auth)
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
                PoolCategory::Series => e621_api::PoolCategory::Series,
                PoolCategory::Collection => e621_api::PoolCategory::Collection,
            }),
            order: query.order.map(|order| match order {
                PoolOrder::Name => e621_api::PoolOrder::Name,
                PoolOrder::CreatedAt => e621_api::PoolOrder::CreatedAt,
                PoolOrder::UpdatedAt => e621_api::PoolOrder::UpdatedAt,
                PoolOrder::PostCount => e621_api::PoolOrder::PostCount,
            }),
            page: Page::Number(query.page),
            limit: Some(query.limit),
            ..Default::default()
        };
        Ok(self
            .0
            .pools(&query, auth)
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn pool(&self, id: u64, auth: Option<Credentials<'_>>) -> SiteResult<WirePool> {
        Ok(self.0.pool(id, auth).await?.into())
    }

    async fn user_profile(
        &self,
        id: u64,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<WireUserProfile> {
        let user = self.0.user(&id.to_string(), auth).await?;
        Ok(WireUserProfile {
            id: user.id,
            name: user.name,
            created_at: user.created_at,
            is_banned: user.is_banned,
            avatar_id: user.avatar_id,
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
            .comments(post_id, page, COMMENT_LIMIT, auth)
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn comment(&self, id: u64, auth: Option<Credentials<'_>>) -> SiteResult<WireComment> {
        Ok(self.0.comment(id, auth).await?.into())
    }

    async fn hide_comment(&self, id: u64, auth: Credentials<'_>) -> SiteResult<WireComment> {
        Ok(self.0.hide_comment(id, auth).await?.into())
    }

    async fn comment_vote(
        &self,
        id: u64,
        direction: i8,
        auth: Credentials<'_>,
    ) -> SiteResult<WireVote> {
        let result = self.0.vote_comment(id, direction, true, auth).await?;
        Ok(WireVote {
            score: crate::media::clamp_i64(result.score),
            direction: result.our_score,
        })
    }

    async fn delete_comment_vote(&self, id: u64, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self.0.delete_comment_vote(id, auth).await?)
    }

    async fn update_comment(&self, id: u64, body: &str, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self.0.update_comment(id, body, auth).await?)
    }

    async fn create_comment(
        &self,
        post_id: u64,
        body: &str,
        auth: Credentials<'_>,
    ) -> SiteResult<WireComment> {
        Ok(self.0.create_comment(post_id, body, auth).await?.into())
    }

    async fn suggestions(&self, prefix: &str) -> SiteResult<Vec<String>> {
        Ok(self.0.suggestions(prefix).await?)
    }

    async fn artist_suggestions(
        &self,
        prefix: &str,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<String>> {
        let query = TagQuery {
            name_matches: Some(format!("{prefix}*")),
            category: Some(TagCategory::Artist),
            order: Some(TagOrder::Count),
            hide_empty: Some(true),
            limit: Some(SUGGESTION_LIMIT),
            ..Default::default()
        };
        Ok(self
            .0
            .tags(&query, auth)
            .await?
            .into_iter()
            .map(|tag| tag.name)
            .collect())
    }

    async fn settings(&self, auth: Credentials<'_>) -> SiteResult<WireAccountSettings> {
        Ok(self.0.settings(auth).await?.into())
    }

    async fn save_settings(
        &self,
        id: u64,
        changes: Value,
        auth: Credentials<'_>,
    ) -> SiteResult<WireAccountSettings> {
        Ok(self.0.update_settings(id, &changes, auth).await?.into())
    }

    async fn verify(&self, auth: Credentials<'_>) -> SiteResult<WireIdentity> {
        let account = self.0.settings(auth).await?;
        if account.id == 0 || account.name.eq_ignore_ascii_case("anonymous") {
            return Err(ErrorCode::Auth.into());
        }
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
        let mut tags = format!("fav:{}", auth.0);
        if safe_only {
            tags.push_str(" rating:s");
        }
        self.search(&tags, page, limit, Some(auth))
            .await
            .map(WireFavorites::new)
    }

    async fn public_favorites(
        &self,
        owner_id: u64,
        page: u32,
        limit: u32,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<WireFavorites> {
        let posts = self.0.favorites(Some(owner_id), page, limit, auth).await?;
        Ok(WireFavorites::new(
            posts.into_iter().map(Into::into).collect(),
        ))
    }

    async fn set_favorite(&self, id: u64, enabled: bool, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self.0.set_favorite(id, enabled, auth).await?)
    }
}

impl From<AsyncError> for BridgeError {
    fn from(error: AsyncError) -> Self {
        if let Some(status) = error.status() {
            return Self::http(status, error.retry_after());
        }
        match error {
            AsyncError::InvalidBaseUrl
            | AsyncError::InvalidUserAgent
            | AsyncError::RequestRejected => ErrorCode::BadRequest,
            AsyncError::Json { .. } => ErrorCode::Decode,
            _ => ErrorCode::Network,
        }
        .into()
    }
}

impl From<e621_api::Pool> for WirePool {
    fn from(value: e621_api::Pool) -> Self {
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

impl From<e621_api::Note> for WireNote {
    fn from(value: e621_api::Note) -> Self {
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

impl From<e621_api::AccountSettings> for WireAccountSettings {
    fn from(value: e621_api::AccountSettings) -> Self {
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

impl From<e621_api::Post> for WirePost {
    fn from(value: e621_api::Post) -> Self {
        Self {
            id: value.id,
            uploader_id: value.uploader_id,
            uploader_name: value.uploader_name,
            preview: value.preview,
            sample: value.sample,
            original: value.original,
            video: value.video,
            video_sources: value.video_sources.into_iter().map(Into::into).collect(),
            ext: value.ext,
            width: value.width,
            height: value.height,
            score: value.score,
            vote: value.vote,
            favorites: value.favorites,
            rating: value.rating,
            artists: value.artists,
            tags: value.tags,
            tag_groups: value.tag_groups,
            description: value.description,
            favorited: value.favorited,
            pool_ids: value.pool_ids,
            parent_id: value.parent_id,
            child_ids: value.child_ids,
            has_notes: value.has_notes,
        }
    }
}

impl From<e621_api::VideoSource> for WireVideoSource {
    fn from(value: e621_api::VideoSource) -> Self {
        Self {
            kind: value.kind,
            url: value.url,
            width: value.width,
            height: value.height,
            codec: value.codec,
            size: value.size,
        }
    }
}

impl From<e621_api::Comment> for WireComment {
    fn from(value: e621_api::Comment) -> Self {
        Self {
            id: value.id,
            post_id: value.post_id,
            creator_id: value.creator_id,
            creator_name: value.creator_name,
            created_at: value.created_at,
            score: value.score,
            is_hidden: value.is_hidden,
            body: value.body,
            updated_at: value.updated_at,
            updater_id: value.updater_id,
            updater_name: value.updater_name,
            do_not_bump_post: value.do_not_bump_post,
            is_sticky: value.is_sticky,
            warning_type: value.warning_type,
            warning_user_id: value.warning_user_id,
            vote: value.vote,
        }
    }
}
