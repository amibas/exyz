use std::collections::HashMap;

use serde_json::Value;

use crate::wire::{
    BridgeError, ErrorCode, PoolSearch, Scale, WireAccountSettings, WireComment, WireFavorites,
    WireIdentity, WireNote, WirePool, WirePost, WireUserProfile, WireVote,
};

pub(crate) type Auth<'a> = (&'a str, &'a str);
pub(crate) type SiteResult<T> = Result<T, BridgeError>;
pub(crate) const SUGGESTION_LIMIT: u32 = 20;
pub(crate) const NOTE_LIMIT: u32 = 320;
pub(crate) const COMMENT_LIMIT: u32 = 10;

pub(crate) trait SiteAdapter {
    const SUPPORTS_AVATARS: bool = false;

    async fn search(
        &self,
        tags: &str,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> SiteResult<Vec<WirePost>>;

    async fn popular(
        &self,
        scale: Scale,
        date: &str,
        safe_only: bool,
        auth: Option<Auth<'_>>,
    ) -> SiteResult<Vec<WirePost>>;

    async fn account_avatar(
        &self,
        _safe_only: bool,
        _auth: Auth<'_>,
    ) -> SiteResult<Option<String>> {
        Err(ErrorCode::Unsupported.into())
    }

    async fn avatar_previews(
        &self,
        _ids: &[u64],
        _safe_only: bool,
    ) -> SiteResult<HashMap<u64, String>> {
        Err(ErrorCode::Unsupported.into())
    }

    async fn tag_counts(&self, tags: &[String]) -> SiteResult<HashMap<String, u64>>;
    async fn post(&self, id: u64, auth: Option<Auth<'_>>) -> SiteResult<WirePost>;
    async fn post_vote(&self, id: u64, direction: i8, auth: Auth<'_>) -> SiteResult<WireVote>;
    async fn delete_post_vote(&self, id: u64, auth: Auth<'_>) -> SiteResult<()>;
    async fn notes(&self, post_id: u64, auth: Option<Auth<'_>>) -> SiteResult<Vec<WireNote>>;
    async fn pools(&self, query: PoolSearch, auth: Option<Auth<'_>>) -> SiteResult<Vec<WirePool>>;
    async fn pool(&self, id: u64, auth: Option<Auth<'_>>) -> SiteResult<WirePool>;
    async fn user_profile(&self, id: u64, auth: Option<Auth<'_>>) -> SiteResult<WireUserProfile>;
    async fn comments(
        &self,
        post_id: u64,
        page: u32,
        auth: Option<Auth<'_>>,
    ) -> SiteResult<Vec<WireComment>>;
    async fn comment(&self, id: u64, auth: Option<Auth<'_>>) -> SiteResult<WireComment>;
    async fn hide_comment(&self, id: u64, auth: Auth<'_>) -> SiteResult<WireComment>;
    async fn comment_vote(&self, id: u64, direction: i8, auth: Auth<'_>) -> SiteResult<WireVote>;
    async fn delete_comment_vote(&self, id: u64, auth: Auth<'_>) -> SiteResult<()>;
    async fn update_comment(&self, id: u64, body: &str, auth: Auth<'_>) -> SiteResult<()>;
    async fn create_comment(
        &self,
        post_id: u64,
        body: &str,
        auth: Auth<'_>,
    ) -> SiteResult<WireComment>;
    async fn suggestions(&self, prefix: &str) -> SiteResult<Vec<String>>;
    async fn artist_suggestions(
        &self,
        prefix: &str,
        auth: Option<Auth<'_>>,
    ) -> SiteResult<Vec<String>>;
    async fn settings(&self, auth: Auth<'_>) -> SiteResult<WireAccountSettings>;
    async fn save_settings(
        &self,
        id: u64,
        changes: Value,
        auth: Auth<'_>,
    ) -> SiteResult<WireAccountSettings>;
    async fn verify(&self, auth: Auth<'_>) -> SiteResult<WireIdentity>;
    async fn favorites(
        &self,
        page: u32,
        limit: u32,
        safe_only: bool,
        auth: Auth<'_>,
    ) -> SiteResult<WireFavorites>;
    async fn public_favorites(
        &self,
        owner_id: u64,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> SiteResult<WireFavorites>;
    async fn set_favorite(&self, id: u64, enabled: bool, auth: Auth<'_>) -> SiteResult<()>;
}
