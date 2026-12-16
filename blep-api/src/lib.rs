//! A blocking client for [Blep](https://blep.art/help/api).
//! Blep accounts, API keys, and resource IDs are scoped to Blep.
mod client;
mod model;

pub use client::{Auth, Client, Error};
pub use model::{
    Comment, File, Media, Note, NoteEdit, NoteQuery, Pool, PoolCategory, PoolDraft, PoolOrder,
    PoolQuery, PoolUpdate, PopularScale, Post, PostFlags, PostPage, PostRelationships, PostUpdate,
    Score, Tag, TagCategory, TagOrder, TagQuery, TagRelation, TagRelationOrder, TagRelationQuery,
    VoteResult,
};
