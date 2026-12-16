//! A blocking client for [Blep](https://blep.art/help/api).
//! Blep accounts, API keys, and resource IDs are scoped to Blep.
mod client;
mod model;

pub use client::{Auth, Client, Error};
pub use model::{Comment, File, Media, PopularScale, Post, PostPage, Score, Tag};
