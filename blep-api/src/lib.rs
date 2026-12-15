//! A blocking client for [Blep](https://blep.art/help/api). Supply Blep credentials only.
mod client;
mod model;

pub use client::{Auth, Client, Error};
pub use model::{Comment, File, Media, PopularScale, Post, Score, Tag};
