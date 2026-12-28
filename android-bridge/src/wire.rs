use std::collections::HashMap;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub(crate) enum WireOp {
    Search {
        tags: String,
        page: u32,
        limit: u32,
    },
    Popular {
        scale: Scale,
        date: String,
        safe_only: bool,
    },
    AccountAvatar {
        safe_only: bool,
    },
    AvatarPreviews {
        ids: Vec<u64>,
        safe_only: bool,
    },
    TagCounts {
        tags: Vec<String>,
    },
    Post {
        id: u64,
    },
    PostVote {
        id: u64,
        direction: i8,
    },
    Notes {
        post_id: u64,
    },
    Pools(PoolSearch),
    Pool {
        id: u64,
    },
    UserProfile {
        id: u64,
    },
    Comments {
        post_id: u64,
        page: u32,
    },
    Comment {
        id: u64,
    },
    HideComment {
        id: u64,
    },
    CommentVote {
        id: u64,
        direction: i8,
    },
    UpdateComment {
        id: u64,
        body: String,
    },
    CreateComment {
        post_id: u64,
        body: String,
    },
    Suggestions {
        prefix: String,
    },
    ArtistSuggestions {
        prefix: String,
    },
    Settings,
    SaveSettings {
        id: u64,
        changes: Map<String, Value>,
    },
    Verify,
    Favorites {
        page: u32,
        limit: u32,
        safe_only: bool,
    },
    PublicFavorites {
        owner_id: u64,
        page: u32,
        limit: u32,
    },
    SetFavorite {
        id: u64,
        enabled: bool,
    },
}

#[derive(Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Scale {
    Day,
    Week,
    Month,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct PoolSearch {
    pub name_matches: Option<String>,
    pub description_matches: Option<String>,
    pub category: Option<PoolCategory>,
    pub order: Option<PoolOrder>,
    pub page: u32,
    pub limit: u32,
}

#[derive(Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum PoolCategory {
    Series,
    Collection,
}

#[derive(Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum PoolOrder {
    Name,
    CreatedAt,
    UpdatedAt,
    PostCount,
}

#[derive(Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum WireEnvelope {
    Ok(WireValue),
    Err(BridgeError),
}

impl From<Result<WireValue, BridgeError>> for WireEnvelope {
    fn from(result: Result<WireValue, BridgeError>) -> Self {
        match result {
            Ok(value) => Self::Ok(value),
            Err(error) => Self::Err(error),
        }
    }
}

#[derive(Serialize)]
#[serde(untagged)]
pub(crate) enum WireValue {
    Posts(Vec<WirePost>),
    Favorites(WireFavorites),
    Post(WirePost),
    Vote(WireVote),
    Avatar(Option<String>),
    AvatarPreviews(HashMap<u64, String>),
    TagCounts(HashMap<String, u64>),
    Notes(Vec<WireNote>),
    Pools(Vec<WirePool>),
    Pool(WirePool),
    UserProfile(WireUserProfile),
    Comments(Vec<WireComment>),
    Comment(WireComment),
    Suggestions(Vec<String>),
    Settings(WireAccountSettings),
    Identity(WireIdentity),
    Empty {},
}

#[derive(Serialize)]
pub(crate) struct WireFavorites {
    pub posts: Vec<WirePost>,
    pub raw_count: usize,
}

impl WireFavorites {
    pub fn new(posts: Vec<WirePost>) -> Self {
        Self {
            raw_count: posts.len(),
            posts,
        }
    }
}

#[derive(Clone, Copy, Serialize)]
pub(crate) struct BridgeError {
    pub code: ErrorCode,
    http_status: Option<u16>,
    retry_after_ms: Option<u64>,
}

impl BridgeError {
    pub fn http(status: u16, retry_after: Option<Duration>) -> Self {
        let code = match status {
            401 => ErrorCode::Auth,
            403 => ErrorCode::Denied,
            404 => ErrorCode::NotFound,
            410 => ErrorCode::PageLimit,
            400 | 412 | 422 => ErrorCode::BadRequest,
            429 | 503 => ErrorCode::Limited,
            _ => ErrorCode::Network,
        };
        Self {
            code,
            http_status: Some(status),
            retry_after_ms: retry_after
                .map(|delay| delay.as_millis().min(u128::from(u64::MAX)) as u64),
        }
    }
}

impl From<ErrorCode> for BridgeError {
    fn from(code: ErrorCode) -> Self {
        Self {
            code,
            http_status: None,
            retry_after_ms: None,
        }
    }
}

#[derive(Clone, Copy, Debug, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum ErrorCode {
    Auth,
    Denied,
    NotFound,
    PageLimit,
    BadRequest,
    Limited,
    Network,
    Decode,
    Cancelled,
    Unsupported,
}

#[derive(Serialize)]
pub(crate) struct WireVote {
    pub score: i32,
    pub direction: i8,
}

#[derive(Serialize)]
pub(crate) struct WirePost {
    pub id: u64,
    pub uploader_id: u64,
    pub uploader_name: String,
    pub preview: String,
    pub sample: String,
    pub original: String,
    pub video: String,
    pub video_sources: Vec<WireVideoSource>,
    pub ext: String,
    pub width: i32,
    pub height: i32,
    pub score: i32,
    pub vote: Option<i8>,
    pub favorites: i32,
    pub rating: String,
    pub artists: Vec<String>,
    pub tags: Vec<String>,
    pub tag_groups: Vec<(String, usize)>,
    pub description: String,
    pub favorited: bool,
    pub pool_ids: Vec<u64>,
    pub parent_id: Option<u64>,
    pub child_ids: Vec<u64>,
    pub has_notes: bool,
}

#[derive(Serialize)]
pub(crate) struct WireVideoSource {
    pub kind: String,
    pub url: String,
    pub width: i32,
    pub height: i32,
    pub codec: String,
    pub size: u64,
}

#[derive(Serialize)]
pub(crate) struct WireComment {
    pub id: u64,
    pub post_id: u64,
    pub creator_id: u64,
    pub creator_name: String,
    pub created_at: String,
    pub score: i32,
    pub is_hidden: bool,
    pub body: String,
    pub updated_at: Option<String>,
    pub updater_id: Option<u64>,
    pub updater_name: Option<String>,
    pub do_not_bump_post: bool,
    pub is_sticky: bool,
    pub warning_type: Option<String>,
    pub warning_user_id: Option<u64>,
    pub vote: Option<i8>,
}

#[derive(Serialize)]
pub(crate) struct WirePool {
    pub id: u64,
    pub name: String,
    pub description: String,
    pub category: String,
    pub is_active: bool,
    pub post_count: u64,
    pub post_ids: Vec<u64>,
    pub created_at: Option<String>,
    pub updated_at: Option<String>,
    pub creator_name: Option<String>,
    pub creator_id: Option<u64>,
}

#[derive(Serialize)]
pub(crate) struct WireUserProfile {
    pub id: u64,
    pub name: String,
    pub created_at: Option<String>,
    pub is_banned: bool,
    pub avatar_id: Option<u64>,
    pub profile_about: String,
    pub profile_artinfo: String,
    pub post_upload_count: Option<i64>,
    pub comment_count: Option<i64>,
    pub favorite_count: Option<i64>,
}

#[derive(Serialize)]
pub(crate) struct WireNote {
    pub id: u64,
    pub post_id: u64,
    pub x: u32,
    pub y: u32,
    pub width: u32,
    pub height: u32,
    pub is_active: bool,
    pub body: String,
    pub creator_name: Option<String>,
    pub creator_id: Option<u64>,
    pub created_at: Option<String>,
    pub updated_at: Option<String>,
    pub version: u32,
}

#[derive(Serialize)]
pub(crate) struct WireAccountSettings {
    pub id: u64,
    pub name: String,
    pub avatar_id: Option<u64>,
    pub profile_about: String,
    pub profile_artinfo: String,
    pub blacklisted_tags: String,
    pub blacklist_users: bool,
    pub enable_safe_mode: bool,
    pub comment_threshold: i32,
    pub hide_comments: bool,
    pub description_collapsed_initially: bool,
    pub show_post_statistics: bool,
}

#[derive(Serialize)]
pub(crate) struct WireIdentity {
    pub id: u64,
    pub name: String,
}
