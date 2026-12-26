//! Rate-limited client for the e621 JSON API.

#[cfg(feature = "blocking")]
mod blocking;
mod client;
mod comment;
#[cfg(feature = "async")]
mod config;
mod error;
#[cfg(feature = "async")]
mod limiter;
mod post;
mod resources;
mod settings;

#[cfg(all(test, feature = "async"))]
mod async_tests;
#[cfg(all(test, feature = "async"))]
mod tests;

#[cfg(feature = "blocking")]
pub use blocking::Client;
#[cfg(feature = "async")]
pub use client::AsyncClient;
pub use client::{Pool, PopularScale};
pub use comment::Comment;
#[cfg(feature = "async")]
pub use config::ClientConfig;
pub use error::{AsyncError, Error};
#[cfg(feature = "async")]
pub use limiter::AsyncRateLimiter;
pub use post::{Post, VideoSource};
pub use resources::{
    CommentVoteResult, Note, NoteEdit, NoteQuery, Page, PoolCategory, PoolDraft, PoolOrder,
    PoolQuery, PoolUpdate, PostFlag, PostFlagDraft, PostFlagQuery, PostUpdate, Tag, TagCategory,
    TagOrder, TagQuery, TagRelation, TagRelationOrder, TagRelationQuery, UploadDraft, UploadResult,
    User, VoteResult,
};
pub use settings::AccountSettings;
