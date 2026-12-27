use crate::AsyncError;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Canonical 9-category tag group order emitted by Floofgens Glutamate v2 (`?mode=extended`).
pub const TAG_CATEGORIES: [&str; 9] = [
    "general",
    "artist",
    "contributor",
    "copyright",
    "character",
    "species",
    "invalid",
    "meta",
    "lore",
];

/// Categorized tags returned by Glutamate v2 in `?mode=extended`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize, Serialize)]
pub struct PostTags {
    #[serde(default)]
    pub general: Vec<String>,
    #[serde(default)]
    pub artist: Vec<String>,
    #[serde(default)]
    pub contributor: Vec<String>,
    #[serde(default)]
    pub copyright: Vec<String>,
    #[serde(default)]
    pub character: Vec<String>,
    #[serde(default)]
    pub species: Vec<String>,
    #[serde(default)]
    pub invalid: Vec<String>,
    #[serde(default)]
    pub meta: Vec<String>,
    #[serde(default)]
    pub lore: Vec<String>,
}

impl PostTags {
    /// Borrow the tags for one category name (e.g. `"artist"`).
    pub fn get(&self, category: &str) -> &[String] {
        match category {
            "general" => &self.general,
            "artist" => &self.artist,
            "contributor" => &self.contributor,
            "copyright" => &self.copyright,
            "character" => &self.character,
            "species" => &self.species,
            "invalid" => &self.invalid,
            "meta" => &self.meta,
            "lore" => &self.lore,
            _ => &[],
        }
    }

    /// Iterate categories in Floofgens's canonical 9-group order.
    pub fn iter(&self) -> impl Iterator<Item = (&'static str, &[String])> {
        [
            ("general", self.general.as_slice()),
            ("artist", self.artist.as_slice()),
            ("contributor", self.contributor.as_slice()),
            ("copyright", self.copyright.as_slice()),
            ("character", self.character.as_slice()),
            ("species", self.species.as_slice()),
            ("invalid", self.invalid.as_slice()),
            ("meta", self.meta.as_slice()),
            ("lore", self.lore.as_slice()),
        ]
        .into_iter()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum PopularScale {
    Day,
    Week,
    Month,
}

impl PopularScale {
    pub(crate) fn as_str(self) -> &'static str {
        match self {
            Self::Day => "day",
            Self::Week => "week",
            Self::Month => "month",
        }
    }
}

/// Pagination for Floofgens list endpoints. ID cursors use Floofgens post/tag/pool ID order.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum PostPage {
    /// Omit the page parameter and let Floofgens return the first page.
    #[default]
    First,
    /// A one-based page number. Zero is treated as the first numbered page.
    Number(u32),
    /// Return records with IDs below this Floofgens ID (`b<id>`).
    Before(u64),
    /// Return records with IDs above this Floofgens ID (`a<id>`).
    After(u64),
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize, Serialize)]
pub struct FileMeta {
    #[serde(default)]
    pub md5: Option<String>,
    #[serde(default)]
    pub ext: String,
    #[serde(default)]
    pub size: Option<u64>,
    #[serde(default)]
    pub duration: Option<f64>,
    #[serde(default)]
    pub has_sample: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize, Serialize)]
pub struct OriginalFile {
    #[serde(default)]
    pub width: u32,
    #[serde(default)]
    pub height: u32,
    #[serde(default)]
    pub url: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize, Serialize)]
pub struct ImageMedia {
    #[serde(default)]
    pub width: u32,
    #[serde(default)]
    pub height: u32,
    #[serde(default)]
    pub jpg: Option<String>,
    #[serde(default)]
    pub webp: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize, Serialize)]
pub struct VideoRendition {
    #[serde(default)]
    pub fps: Option<f64>,
    #[serde(default)]
    pub codec: Option<String>,
    #[serde(default)]
    pub size: Option<u64>,
    #[serde(default)]
    pub width: Option<u32>,
    #[serde(default)]
    pub height: Option<u32>,
    #[serde(default)]
    pub url: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize, Serialize)]
pub struct VideoMedia {
    #[serde(default)]
    pub has: bool,
    #[serde(default)]
    pub original: Option<VideoRendition>,
    #[serde(default)]
    pub variants: BTreeMap<String, VideoRendition>,
    #[serde(default)]
    pub samples: BTreeMap<String, VideoRendition>,
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize, Serialize)]
pub struct Pool {
    pub id: u64,
    pub name: String,
    #[serde(default)]
    pub creator_id: Option<u64>,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub is_active: bool,
    #[serde(default)]
    pub post_ids: Vec<u64>,
    #[serde(default)]
    pub created_at: Option<String>,
    #[serde(default)]
    pub updated_at: Option<String>,
    #[serde(default)]
    pub category: String,
    #[serde(default)]
    pub creator_name: Option<String>,
    #[serde(default)]
    pub post_count: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum PoolCategory {
    Series,
    Collection,
}

impl PoolCategory {
    pub(crate) fn as_str(self) -> &'static str {
        match self {
            Self::Series => "series",
            Self::Collection => "collection",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum PoolOrder {
    Name,
    CreatedAt,
    UpdatedAt,
    PostCount,
}

impl PoolOrder {
    pub(crate) fn as_str(self) -> &'static str {
        match self {
            Self::Name => "name",
            Self::CreatedAt => "created_at",
            Self::UpdatedAt => "updated_at",
            Self::PostCount => "post_count",
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct PoolQuery {
    pub name_matches: Option<String>,
    pub ids: Option<Vec<u64>>,
    pub description_matches: Option<String>,
    pub creator_name: Option<String>,
    pub creator_id: Option<u64>,
    pub is_active: Option<bool>,
    pub category: Option<PoolCategory>,
    pub order: Option<PoolOrder>,
    pub limit: Option<u32>,
    pub page: PostPage,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TagCategory {
    General,
    Artist,
    Contributor,
    Copyright,
    Character,
    Species,
    Invalid,
    Meta,
    Lore,
}

impl TagCategory {
    pub fn value(self) -> u32 {
        match self {
            Self::General => 0,
            Self::Artist => 1,
            Self::Contributor => 2,
            Self::Copyright => 3,
            Self::Character => 4,
            Self::Species => 5,
            Self::Invalid => 6,
            Self::Meta => 7,
            Self::Lore => 8,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TagOrder {
    Date,
    Count,
    Name,
}

impl TagOrder {
    pub(crate) fn as_str(self) -> &'static str {
        match self {
            Self::Date => "date",
            Self::Count => "count",
            Self::Name => "name",
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct TagQuery {
    pub name: Option<String>,
    pub name_matches: Option<String>,
    pub category: Option<TagCategory>,
    pub order: Option<TagOrder>,
    pub hide_empty: Option<bool>,
    pub limit: Option<u32>,
    pub page: PostPage,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize, Serialize)]
pub struct Tag {
    pub id: u64,
    pub name: String,
    #[serde(default)]
    pub category: u32,
    #[serde(default)]
    pub post_count: i64,
    #[serde(default)]
    pub related_tags: Option<String>,
    #[serde(default)]
    pub related_tags_updated_at: Option<String>,
    #[serde(default)]
    pub is_locked: bool,
    #[serde(default)]
    pub created_at: Option<String>,
    #[serde(default)]
    pub updated_at: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize, Serialize)]
pub struct Comment {
    pub id: u64,
    pub post_id: u64,
    #[serde(default)]
    pub creator_id: u64,
    #[serde(default)]
    pub creator_name: String,
    #[serde(default)]
    pub created_at: String,
    #[serde(default)]
    pub score: i64,
    #[serde(default)]
    pub is_hidden: bool,
    #[serde(default)]
    pub body: Option<String>,
    #[serde(default)]
    pub updated_at: Option<String>,
    #[serde(default)]
    pub updater_id: Option<u64>,
    #[serde(default)]
    pub updater_name: Option<String>,
    #[serde(default)]
    pub do_not_bump_post: bool,
    #[serde(default)]
    pub is_sticky: bool,
    #[serde(default)]
    pub warning_type: Option<String>,
    #[serde(default)]
    pub warning_user_id: Option<u64>,
    #[serde(default)]
    pub vote: Option<i8>,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize, Serialize)]
pub struct Identity {
    pub id: u64,
    pub name: String,
}

/// Authenticated account preferences exposed by the app.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct AccountSettings {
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

/// Preference fields that may be sent to `PATCH /users/{id}.json`.
/// `id` and `name` are intentionally absent and can never be updated.
const PATCH_FIELDS: [&str; 10] = [
    "avatar_id",
    "profile_about",
    "profile_artinfo",
    "blacklisted_tags",
    "blacklist_users",
    "enable_safe_mode",
    "comment_threshold",
    "hide_comments",
    "description_collapsed_initially",
    "show_post_statistics",
];

#[derive(Deserialize)]
struct RawAccountSettings {
    #[serde(default)]
    id: Option<u64>,
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    avatar_id: Option<u64>,
    #[serde(default)]
    profile_about: Option<String>,
    #[serde(default)]
    profile_artinfo: Option<String>,
    #[serde(default)]
    blacklisted_tags: Option<String>,
    #[serde(default)]
    blacklist_users: Option<bool>,
    #[serde(default)]
    enable_safe_mode: Option<bool>,
    #[serde(default)]
    comment_threshold: Option<i32>,
    #[serde(default)]
    hide_comments: Option<bool>,
    #[serde(default)]
    description_collapsed_initially: Option<bool>,
    #[serde(default)]
    show_post_statistics: Option<bool>,
}

pub(crate) fn parse_account_settings(body: &[u8]) -> Result<AccountSettings, AsyncError> {
    let raw: RawAccountSettings = serde_json::from_slice(body)?;
    let Some(id) = raw.id.filter(|id| *id > 0) else {
        return Err(AsyncError::AuthenticationFailed);
    };
    let name = raw.name.unwrap_or_default();
    if name.trim().is_empty() || name.trim().eq_ignore_ascii_case("anonymous") {
        return Err(AsyncError::AuthenticationFailed);
    }
    Ok(AccountSettings {
        id,
        name,
        avatar_id: raw.avatar_id,
        profile_about: raw.profile_about.unwrap_or_default(),
        profile_artinfo: raw.profile_artinfo.unwrap_or_default(),
        blacklisted_tags: raw.blacklisted_tags.unwrap_or_default(),
        blacklist_users: raw.blacklist_users.unwrap_or(false),
        enable_safe_mode: raw.enable_safe_mode.unwrap_or(true),
        comment_threshold: raw.comment_threshold.unwrap_or(0),
        hide_comments: raw.hide_comments.unwrap_or(false),
        description_collapsed_initially: raw.description_collapsed_initially.unwrap_or(false),
        show_post_statistics: raw.show_post_statistics.unwrap_or(false),
    })
}

/// Build form fields for changed, whitelisted preferences only.
/// Unknown keys (including `id` and `name`) are ignored. A null or zero
/// `avatar_id` sends `0`, which clears the avatar server-side.
pub(crate) fn patch_form(changes: &serde_json::Value) -> Result<Vec<(String, String)>, AsyncError> {
    let object = changes.as_object().ok_or(AsyncError::Invalid)?;
    let mut form = Vec::new();
    for field in PATCH_FIELDS {
        let Some(value) = object.get(field) else {
            continue;
        };
        let encoded = match field {
            "profile_about" | "profile_artinfo" | "blacklisted_tags" => {
                value.as_str().ok_or(AsyncError::Invalid)?.to_owned()
            }
            "blacklist_users"
            | "enable_safe_mode"
            | "hide_comments"
            | "description_collapsed_initially"
            | "show_post_statistics" => match value.as_bool().ok_or(AsyncError::Invalid)? {
                true => "true".to_owned(),
                false => "false".to_owned(),
            },
            "comment_threshold" => {
                let threshold = value.as_i64().ok_or(AsyncError::Invalid)?;
                i32::try_from(threshold)
                    .map_err(|_| AsyncError::Invalid)?
                    .to_string()
            }
            "avatar_id" => match value {
                serde_json::Value::Null => "0".to_owned(),
                serde_json::Value::Number(number) => {
                    number.as_u64().ok_or(AsyncError::Invalid)?.to_string()
                }
                _ => return Err(AsyncError::Invalid),
            },
            _ => continue,
        };
        form.push((format!("user[{field}]"), encoded));
    }
    Ok(form)
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize, Serialize)]
pub struct Note {
    pub id: u64,
    #[serde(default)]
    pub creator_id: Option<u64>,
    pub post_id: u64,
    pub x: u32,
    pub y: u32,
    pub width: u32,
    pub height: u32,
    #[serde(default)]
    pub is_active: bool,
    pub body: String,
    #[serde(default)]
    pub created_at: Option<String>,
    #[serde(default)]
    pub updated_at: Option<String>,
    #[serde(default)]
    pub version: u32,
    #[serde(default)]
    pub creator_name: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize, Serialize)]
pub struct PostFiles {
    #[serde(default)]
    pub meta: FileMeta,
    #[serde(default)]
    pub original: OriginalFile,
    #[serde(default)]
    pub preview: ImageMedia,
    #[serde(default)]
    pub sample: ImageMedia,
    #[serde(default)]
    pub video: Option<VideoMedia>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize, Serialize)]
pub struct Score {
    #[serde(default)]
    pub up: i64,
    #[serde(default)]
    pub down: i64,
    #[serde(default)]
    pub total: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Deserialize, Serialize)]
pub struct PostStats {
    #[serde(default)]
    pub score: Score,
    #[serde(default)]
    pub fav_count: u64,
    #[serde(default)]
    pub is_favorited: bool,
    #[serde(default)]
    pub vote: i8,
    #[serde(default)]
    pub comment_count: u64,
    #[serde(default)]
    pub hotness: Option<f64>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize, Serialize)]
pub struct PostFlags {
    #[serde(default)]
    pub pending: bool,
    #[serde(default)]
    pub flagged: bool,
    #[serde(default)]
    pub note_locked: bool,
    #[serde(default)]
    pub status_locked: bool,
    #[serde(default)]
    pub rating_locked: bool,
    #[serde(default)]
    pub deleted: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize, Serialize)]
pub struct PostHas {
    #[serde(default)]
    pub parent: bool,
    #[serde(default)]
    pub children: bool,
    #[serde(default)]
    pub active_children: bool,
    #[serde(default)]
    pub notes: bool,
    #[serde(default)]
    pub sample: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize, Serialize)]
pub struct PostRelationships {
    #[serde(default)]
    pub parent_id: Option<u64>,
    #[serde(default)]
    pub children: Vec<u64>,
}

#[derive(Debug, Clone, PartialEq, Deserialize, Serialize)]
pub struct Post {
    pub id: u64,
    #[serde(default)]
    pub created_at: String,
    #[serde(default)]
    pub updated_at: Option<String>,
    #[serde(default)]
    pub change_seq: Option<u64>,
    #[serde(default)]
    pub files: PostFiles,
    #[serde(default)]
    pub uploader_id: Option<u64>,
    #[serde(default)]
    pub uploader_name: Option<String>,
    #[serde(default)]
    pub approver_id: Option<u64>,
    #[serde(default)]
    pub stats: PostStats,
    #[serde(default)]
    pub flags: PostFlags,
    #[serde(default)]
    pub has: PostHas,
    #[serde(default)]
    pub relationships: PostRelationships,
    #[serde(default)]
    pub pools: Vec<u64>,
    #[serde(default)]
    pub rating: String,
    #[serde(default)]
    pub locked_tags: Vec<String>,
    #[serde(default)]
    pub sources: Vec<String>,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default)]
    pub tags: PostTags,
}
