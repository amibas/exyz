use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Pagination for Blep post searches. ID cursors use Blep's ID order.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PostPage {
    /// Omit the page parameter and let Blep return the first page.
    First,
    /// A one-based page number. Zero is treated as the first numbered page.
    Number(u32),
    /// Return posts with IDs below this Blep post ID.
    Before(u64),
    /// Return posts with IDs above this Blep post ID.
    After(u64),
}

#[derive(Debug, Clone, Copy, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum PopularScale {
    Day,
    Week,
    Month,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct File {
    pub url: Option<String>,
    pub width: u32,
    pub height: u32,
    pub ext: String,
    pub size: Option<u64>,
    pub md5: Option<String>,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct Media {
    pub url: Option<String>,
    pub alt: Option<String>,
    pub width: Option<u32>,
    pub height: Option<u32>,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct Score {
    pub up: i64,
    pub down: i64,
    pub total: i64,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct Post {
    pub id: u64,
    pub created_at: String,
    pub file: Option<File>,
    pub preview: Option<Media>,
    pub sample: Option<Media>,
    pub tags: BTreeMap<String, Vec<String>>,
    pub score: Score,
    pub fav_count: u64,
    pub rating: String,
    pub uploader_id: Option<u64>,
    pub uploader_name: Option<String>,
    pub description: Option<String>,
    pub comment_count: u64,
    #[serde(default)]
    pub is_favorited: bool,
}

#[derive(Debug, Deserialize, Serialize)]
pub struct Tag {
    pub id: u64,
    pub name: String,
    pub category: u32,
    pub post_count: i64,
}

#[derive(Debug, Deserialize, Serialize)]
pub struct Comment {
    pub id: u64,
    pub post_id: u64,
    pub creator_id: u64,
    pub creator_name: String,
    pub created_at: String,
    pub score: i64,
    pub is_hidden: bool,
    pub body: Option<String>,
}

#[derive(Deserialize)]
pub(crate) struct Posts {
    pub posts: Vec<Post>,
}
#[derive(Deserialize)]
pub(crate) struct Single {
    pub post: Post,
}
