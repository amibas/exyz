//! Typed async client for [Floofgens](https://floofgens.net) targeting Glutamate v2 (`?mode=extended`).
//! Floofgens accounts, API keys, and resource IDs are scoped to Floofgens.

mod client;
mod error;
mod limiter;
mod model;

pub use client::{AsyncClient, ClientConfig};
pub use error::AsyncError;
pub use limiter::AsyncRateLimiter;
pub use model::{
    AccountSettings, Comment, CommentVoteResult, FileMeta, Identity, ImageMedia, Note, OriginalFile, Pool,
    PoolCategory, PoolOrder, PoolQuery, PopularScale, Post, PostFiles, PostFlags, PostHas,
    PostPage, PostRelationships, PostStats, PostTags, Score, Tag, TagCategory, TagOrder, TagQuery,
    User, VideoMedia, VideoRendition, VoteResult, TAG_CATEGORIES,
};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Auth<'a> {
    pub username: &'a str,
    pub api_key: &'a str,
}
