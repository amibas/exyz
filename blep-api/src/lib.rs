//! Async and synchronous clients for [Blep](https://blep.art/help/api).
//! Blep accounts, API keys, and resource IDs are scoped to Blep.
#[cfg(feature = "blocking")]
mod blocking;
#[cfg(feature = "async")]
mod client;
mod error;
#[cfg(all(test, feature = "async"))]
mod http_tests;
#[cfg(feature = "async")]
mod limiter;
mod model;

#[cfg(feature = "blocking")]
pub use blocking::Client;
#[cfg(feature = "async")]
pub use client::{AsyncClient, ClientConfig};
pub use error::{AsyncError, Error};
#[cfg(feature = "async")]
pub use limiter::AsyncRateLimiter;

#[derive(Clone, Copy)]
pub struct Auth<'a> {
    pub username: &'a str,
    pub api_key: &'a str,
}
pub use model::{
    AccountSettings, Comment, CommentVoteResult, File, Identity, Media, MediaAlternates, Note,
    NoteEdit, NoteQuery, Pool, PoolCategory, PoolDraft, PoolOrder, PoolQuery, PoolUpdate,
    PopularScale, Post, PostFlag, PostFlagDraft, PostFlagQuery, PostFlags, PostPage,
    PostRelationships, PostUpdate, Score, Tag, TagCategory, TagOrder, TagQuery, TagRelation,
    TagRelationOrder, TagRelationQuery, UploadDraft, UploadResult, User, VideoRendition,
    VoteResult,
};
