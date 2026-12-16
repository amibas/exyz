//! Blocking, rate-limited client for the e621 JSON API.

mod client;
mod comment;
mod error;
mod limiter;
mod post;
mod resources;
mod settings;

#[cfg(test)]
mod tests;

pub use client::{Client, Pool, PopularScale};
pub use comment::Comment;
pub use error::Error;
pub use post::{Post, VideoSource};
pub use resources::{
    CommentVoteResult, Note, NoteEdit, NoteQuery, Page, PoolCategory, PoolDraft, PoolOrder,
    PoolQuery, PoolUpdate, PostFlag, PostFlagDraft, PostFlagQuery, PostUpdate, Tag, TagCategory,
    TagOrder, TagQuery, TagRelation, TagRelationOrder, TagRelationQuery, UploadDraft, UploadResult,
    User, VoteResult,
};
pub use settings::AccountSettings;
