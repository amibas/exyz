use crate::AsyncError;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Pagination for Blep list endpoints. ID cursors use Blep's ID order.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum PostPage {
    /// Omit the page parameter and let Blep return the first page.
    #[default]
    First,
    /// A one-based page number. Zero is treated as the first numbered page.
    Number(u32),
    /// Return records with IDs below this Blep ID.
    Before(u64),
    /// Return records with IDs above this Blep ID.
    After(u64),
}

#[derive(Debug, Clone, Copy, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum PopularScale {
    Day,
    Week,
    Month,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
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

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TagCategory {
    General,
    Artist,
    Character,
    Species,
    Invalid,
    Meta,
}

impl TagCategory {
    pub fn value(self) -> u32 {
        match self {
            Self::General => 0,
            Self::Artist => 1,
            Self::Character => 4,
            Self::Species => 5,
            Self::Invalid => 6,
            Self::Meta => 7,
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct TagQuery {
    pub name_matches: Option<String>,
    pub category: Option<TagCategory>,
    pub order: Option<TagOrder>,
    pub hide_empty: Option<bool>,
    pub has_wiki: Option<bool>,
    pub page: PostPage,
    pub limit: Option<u32>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum TagRelationOrder {
    Status,
    CreatedAt,
    UpdatedAt,
    Name,
    TagCount,
}

impl TagRelationOrder {
    pub(crate) fn as_str(self) -> &'static str {
        match self {
            Self::Status => "status",
            Self::CreatedAt => "created_at",
            Self::UpdatedAt => "updated_at",
            Self::Name => "name",
            Self::TagCount => "tag_count",
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct TagRelationQuery {
    pub name_matches: Option<String>,
    pub antecedent_name: Option<String>,
    pub consequent_name: Option<String>,
    pub antecedent_category: Option<TagCategory>,
    pub consequent_category: Option<TagCategory>,
    pub creator_name: Option<String>,
    pub approver_name: Option<String>,
    pub status: Option<String>,
    pub order: Option<TagRelationOrder>,
    pub page: PostPage,
    pub limit: Option<u32>,
}

#[derive(Debug, Clone, Default)]
pub struct PostFlagQuery {
    pub post_id: Option<u64>,
    pub creator_id: Option<u64>,
    pub creator_name: Option<String>,
    pub page: PostPage,
    pub limit: Option<u32>,
}

#[derive(Debug, Clone)]
pub struct PostFlagDraft {
    pub post_id: u64,
    pub reason_name: String,
    pub parent_id: Option<u64>,
}

#[derive(Debug, Clone)]
pub struct UploadDraft {
    pub tags: String,
    pub source: String,
    pub rating: String,
    pub description: Option<String>,
    pub parent_id: Option<u64>,
    pub referer_url: Option<String>,
    pub md5_confirmation: Option<String>,
    pub as_pending: Option<bool>,
}

#[derive(Debug, Clone, Default)]
pub struct NoteQuery {
    pub body_matches: Option<String>,
    pub post_id: Option<u64>,
    pub post_tags_match: Option<String>,
    pub creator_name: Option<String>,
    pub creator_id: Option<u64>,
    pub is_active: Option<bool>,
    pub limit: Option<u32>,
}

#[derive(Debug, Clone)]
pub struct NoteEdit {
    pub x: u32,
    pub y: u32,
    pub width: u32,
    pub height: u32,
    pub body: String,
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

#[derive(Debug, Clone)]
pub struct PoolDraft {
    pub name: String,
    pub description: String,
    pub category: Option<PoolCategory>,
    pub is_locked: Option<bool>,
}

#[derive(Debug, Clone, Default)]
pub struct PoolUpdate {
    pub name: Option<String>,
    pub description: Option<String>,
    pub post_ids: Option<Vec<u64>>,
    pub is_active: Option<bool>,
    pub category: Option<PoolCategory>,
}

#[derive(Debug, Clone, Default)]
pub struct PostUpdate {
    pub tag_string_diff: Option<String>,
    pub tag_string: Option<String>,
    pub old_tag_string: Option<String>,
    pub source_diff: Option<String>,
    pub source: Option<String>,
    pub old_source: Option<String>,
    pub parent_id: Option<u64>,
    pub old_parent_id: Option<u64>,
    pub description: Option<String>,
    pub old_description: Option<String>,
    pub rating: Option<String>,
    pub old_rating: Option<String>,
    pub is_rating_locked: Option<bool>,
    pub is_note_locked: Option<bool>,
    pub has_embedded_notes: Option<bool>,
    pub edit_reason: Option<String>,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct File {
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub width: u32,
    #[serde(default, deserialize_with = "null_default")]
    pub height: u32,
    #[serde(default, deserialize_with = "null_default")]
    pub ext: String,
    #[serde(default)]
    pub size: Option<u64>,
    #[serde(default)]
    pub md5: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize, Serialize)]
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

#[derive(Debug, Clone, Default, Deserialize, Serialize)]
pub struct MediaAlternates {
    #[serde(default)]
    pub has: Option<bool>,
    #[serde(default)]
    pub original: Option<VideoRendition>,
    #[serde(default)]
    pub variants: Option<BTreeMap<String, Option<VideoRendition>>>,
    #[serde(default)]
    pub samples: Option<BTreeMap<String, Option<VideoRendition>>>,
}

#[derive(Debug, Clone, Default, Deserialize, Serialize)]
pub struct Media {
    #[serde(default)]
    pub has: Option<bool>,
    pub url: Option<String>,
    pub alt: Option<String>,
    pub width: Option<u32>,
    pub height: Option<u32>,
    #[serde(default)]
    pub alternates: Option<MediaAlternates>,
}

#[derive(Debug, Clone, Default, Deserialize, Serialize)]
pub struct Score {
    #[serde(default)]
    pub up: i64,
    #[serde(default)]
    pub down: i64,
    #[serde(default)]
    pub total: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Deserialize, Serialize)]
pub struct Identity {
    pub id: u64,
    pub name: String,
}

#[derive(Debug, Clone, Default, Deserialize, Serialize)]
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

#[derive(Debug, Clone, Default, Deserialize, Serialize)]
pub struct PostRelationships {
    #[serde(default)]
    pub parent_id: Option<u64>,
    #[serde(default)]
    pub has_children: bool,
    #[serde(default)]
    pub has_active_children: bool,
    #[serde(default)]
    pub children: Vec<u64>,
}

fn null_default<'de, D, T>(deserializer: D) -> Result<T, D::Error>
where
    D: serde::Deserializer<'de>,
    T: Deserialize<'de> + Default,
{
    Ok(Option::<T>::deserialize(deserializer)?.unwrap_or_default())
}

fn deserialize_tags<'de, D>(deserializer: D) -> Result<BTreeMap<String, Vec<String>>, D::Error>
where
    D: serde::Deserializer<'de>,
{
    let raw = Option::<BTreeMap<String, Option<Vec<Option<String>>>>>::deserialize(deserializer)?;
    Ok(raw
        .unwrap_or_default()
        .into_iter()
        .map(|(category, list)| {
            let tags = list
                .unwrap_or_default()
                .into_iter()
                .flatten()
                .filter(|tag| !tag.is_empty())
                .collect();
            (category, tags)
        })
        .collect())
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct Post {
    pub id: u64,
    #[serde(default)]
    pub created_at: String,
    #[serde(default)]
    pub updated_at: Option<String>,
    #[serde(default)]
    pub file: Option<File>,
    #[serde(default)]
    pub preview: Option<Media>,
    #[serde(default)]
    pub sample: Option<Media>,
    #[serde(default, deserialize_with = "deserialize_tags")]
    pub tags: BTreeMap<String, Vec<String>>,
    #[serde(default, deserialize_with = "null_default")]
    pub locked_tags: Vec<String>,
    #[serde(default)]
    pub change_seq: Option<u64>,
    #[serde(default, deserialize_with = "null_default")]
    pub flags: PostFlags,
    #[serde(default, deserialize_with = "null_default")]
    pub score: Score,
    #[serde(default)]
    pub vote: Option<i8>,
    #[serde(default, deserialize_with = "null_default")]
    pub fav_count: u64,
    #[serde(default, deserialize_with = "null_default")]
    pub rating: String,
    #[serde(default, deserialize_with = "null_default")]
    pub sources: Vec<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub pools: Vec<u64>,
    #[serde(default, deserialize_with = "null_default")]
    pub relationships: PostRelationships,
    #[serde(default)]
    pub approver_id: Option<u64>,
    #[serde(default)]
    pub uploader_id: Option<u64>,
    #[serde(default)]
    pub uploader_name: Option<String>,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub comment_count: u64,
    #[serde(default)]
    pub is_favorited: bool,
    #[serde(default)]
    pub has_notes: bool,
    #[serde(default)]
    pub duration: Option<f64>,
}

#[derive(Debug, Deserialize, Serialize)]
pub struct Tag {
    pub id: u64,
    pub name: String,
    pub category: u32,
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

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct TagRelation {
    pub id: u64,
    pub status: String,
    pub antecedent_name: String,
    pub consequent_name: String,
    #[serde(default)]
    pub creator_id: Option<u64>,
    #[serde(default)]
    pub approver_id: Option<u64>,
    #[serde(default)]
    pub forum_post_id: Option<u64>,
    #[serde(default)]
    pub forum_topic_id: Option<u64>,
    #[serde(default)]
    pub post_count: Option<i64>,
    #[serde(default)]
    pub reason: Option<String>,
    #[serde(default)]
    pub created_at: Option<String>,
    #[serde(default)]
    pub updated_at: Option<String>,
    #[serde(default)]
    pub descendant_names: Vec<String>,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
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

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct Pool {
    pub id: u64,
    pub name: String,
    #[serde(default)]
    pub creator_id: Option<u64>,
    #[serde(default, deserialize_with = "null_default")]
    pub description: String,
    #[serde(default, deserialize_with = "null_default")]
    pub is_active: bool,
    #[serde(default, deserialize_with = "null_default")]
    pub post_ids: Vec<u64>,
    #[serde(default)]
    pub created_at: Option<String>,
    #[serde(default)]
    pub updated_at: Option<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub category: String,
    #[serde(default)]
    pub creator_name: Option<String>,
    #[serde(default, deserialize_with = "null_default")]
    pub post_count: u64,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct UploadResult {
    #[serde(default)]
    pub success: bool,
    #[serde(default)]
    pub reason: Option<String>,
    #[serde(default)]
    pub location: Option<String>,
    #[serde(default)]
    pub post_id: Option<u64>,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct PostFlag {
    pub id: u64,
    #[serde(default)]
    pub created_at: Option<String>,
    pub post_id: u64,
    #[serde(default)]
    pub creator_id: Option<u64>,
    #[serde(default)]
    pub reason: Option<String>,
    #[serde(default)]
    pub is_resolved: bool,
    #[serde(default)]
    pub updated_at: Option<String>,
    #[serde(default)]
    pub is_deletion: bool,
    #[serde(default)]
    pub reason_name: Option<String>,
    #[serde(default)]
    pub needs_parent_id: bool,
    #[serde(default)]
    pub needs_staff_reason: bool,
    #[serde(rename = "type", default)]
    pub kind: Option<String>,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct VoteResult {
    pub score: i64,
    pub up: i64,
    pub down: i64,
    pub our_score: i8,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct CommentVoteResult {
    pub score: i64,
    pub our_score: i8,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct User {
    pub id: u64,
    #[serde(default)]
    pub created_at: Option<String>,
    pub name: String,
    #[serde(default)]
    pub level: i32,
    #[serde(default)]
    pub level_string: String,
    #[serde(default)]
    pub avatar_id: Option<u64>,
    #[serde(default)]
    pub base_upload_limit: i64,
    #[serde(default)]
    pub upload_karma: i64,
    #[serde(default)]
    pub upload_karma_free: bool,
    #[serde(default)]
    pub post_upload_count: Option<i64>,
    #[serde(default)]
    pub post_update_count: i64,
    #[serde(default)]
    pub note_update_count: i64,
    #[serde(default)]
    pub is_banned: bool,
    #[serde(default)]
    pub can_approve_posts: bool,
    #[serde(default)]
    pub can_upload_free: bool,
    #[serde(default)]
    pub is_verified: bool,
    #[serde(default)]
    pub has_cropped_avatar: bool,
    #[serde(default)]
    pub favorite_count: Option<i64>,
    #[serde(default)]
    pub comment_count: Option<i64>,
    #[serde(default)]
    pub forum_post_count: Option<i64>,
    #[serde(default)]
    pub flag_count: Option<i64>,
    #[serde(default)]
    pub wiki_page_version_count: Option<i64>,
    #[serde(default)]
    pub artist_version_count: Option<i64>,
    #[serde(default)]
    pub pool_version_count: Option<i64>,
    #[serde(default)]
    pub positive_feedback_count: Option<i64>,
    #[serde(default)]
    pub neutral_feedback_count: Option<i64>,
    #[serde(default)]
    pub negative_feedback_count: Option<i64>,
    #[serde(default)]
    pub upload_slots: Option<i64>,
    #[serde(default)]
    pub profile_about: Option<String>,
    #[serde(default)]
    pub profile_artinfo: Option<String>,
}

#[derive(Debug, Deserialize, Serialize)]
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

#[derive(Deserialize)]
pub(crate) struct Posts {
    pub posts: Vec<Post>,
}
#[derive(Deserialize)]
pub(crate) struct Single {
    pub post: Post,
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

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn tag_category_values_match_site_api() {
        assert_eq!(TagCategory::General.value(), 0);
        assert_eq!(TagCategory::Artist.value(), 1);
        assert_eq!(TagCategory::Character.value(), 4);
        assert_eq!(TagCategory::Species.value(), 5);
        assert_eq!(TagCategory::Invalid.value(), 6);
        assert_eq!(TagCategory::Meta.value(), 7);
    }

    #[test]
    fn parses_null_and_missing_settings_without_leaking_other_fields() {
        let body = br#"{
            "id": 42,
            "name": "tester",
            "avatar_id": null,
            "profile_about": null,
            "profile_artinfo": "art info",
            "blacklisted_tags": "",
            "blacklist_users": true,
            "enable_safe_mode": false,
            "comment_threshold": -5,
            "hide_comments": true,
            "description_collapsed_initially": null,
            "show_post_statistics": true,
            "email": "private@example.com",
            "api_key": "secret"
        }"#;
        let settings = parse_account_settings(body).unwrap();
        assert_eq!(
            settings,
            AccountSettings {
                id: 42,
                name: "tester".into(),
                avatar_id: None,
                profile_about: String::new(),
                profile_artinfo: "art info".into(),
                blacklisted_tags: String::new(),
                blacklist_users: true,
                enable_safe_mode: false,
                comment_threshold: -5,
                hide_comments: true,
                description_collapsed_initially: false,
                show_post_statistics: true,
            }
        );

        let value = serde_json::to_value(&settings).unwrap();
        let object = value.as_object().unwrap();
        let mut keys: Vec<&str> = object.keys().map(String::as_str).collect();
        keys.sort_unstable();
        let mut expected = vec![
            "id",
            "name",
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
        expected.sort_unstable();
        assert_eq!(keys, expected);
        assert!(object["avatar_id"].is_null());
        assert!(object["id"].is_u64());
        assert!(object["comment_threshold"].is_i64());
        assert!(object["show_post_statistics"].is_boolean());

        let minimal = parse_account_settings(br#"{"id": 9, "name": "tester"}"#).unwrap();
        assert_eq!(
            minimal,
            AccountSettings {
                id: 9,
                name: "tester".into(),
                avatar_id: None,
                profile_about: String::new(),
                profile_artinfo: String::new(),
                blacklisted_tags: String::new(),
                blacklist_users: false,
                enable_safe_mode: true,
                comment_threshold: 0,
                hide_comments: false,
                description_collapsed_initially: false,
                show_post_statistics: false,
            }
        );
    }

    #[test]
    fn rejects_missing_zero_or_anonymous_identity() {
        for body in [
            &br#"{"id": null, "name": "anonymous"}"#[..],
            &br#"{"id": 7, "name": "Anonymous"}"#[..],
            &br#"{"id": 7, "name": " anonymous "}"#[..],
            &br#"{"id": 0, "name": "someone"}"#[..],
            &br#"{"name": "someone"}"#[..],
        ] {
            assert!(matches!(
                parse_account_settings(body),
                Err(AsyncError::AuthenticationFailed)
            ));
        }
        assert!(matches!(
            parse_account_settings(b"not json"),
            Err(AsyncError::Decode(_))
        ));
    }

    #[test]
    fn patch_form_includes_only_whitelisted_fields() {
        let changes = json!({
            "id": 999,
            "name": "renamed",
            "email": "evil@example.com",
            "is_admin": true,
            "avatar_id": 123,
            "profile_about": "hello",
            "profile_artinfo": "art",
            "blacklisted_tags": "bad_tag another",
            "blacklist_users": true,
            "enable_safe_mode": true,
            "comment_threshold": 3,
            "hide_comments": false,
            "description_collapsed_initially": true,
            "show_post_statistics": false
        });
        assert_eq!(
            patch_form(&changes).unwrap(),
            vec![
                ("user[avatar_id]".to_string(), "123".to_string()),
                ("user[profile_about]".to_string(), "hello".to_string()),
                ("user[profile_artinfo]".to_string(), "art".to_string()),
                (
                    "user[blacklisted_tags]".to_string(),
                    "bad_tag another".to_string()
                ),
                ("user[blacklist_users]".to_string(), "true".to_string()),
                ("user[enable_safe_mode]".to_string(), "true".to_string()),
                ("user[comment_threshold]".to_string(), "3".to_string()),
                ("user[hide_comments]".to_string(), "false".to_string()),
                (
                    "user[description_collapsed_initially]".to_string(),
                    "true".to_string()
                ),
                (
                    "user[show_post_statistics]".to_string(),
                    "false".to_string()
                ),
            ]
        );
    }

    #[test]
    fn patch_form_drops_unknown_identity_and_unchanged_fields() {
        for changes in [
            json!({"id": 1, "name": "x", "email": "x", "unknown": 1}),
            json!({}),
        ] {
            assert!(patch_form(&changes).unwrap().is_empty());
        }
    }

    #[test]
    fn avatar_clear_accepts_null_or_zero() {
        for value in [serde_json::Value::Null, json!(0)] {
            assert_eq!(
                patch_form(&json!({"avatar_id": value})).unwrap(),
                vec![("user[avatar_id]".to_string(), "0".to_string())]
            );
        }
    }

    #[test]
    fn patch_form_rejects_non_object_and_invalid_typed_values() {
        for changes in [
            json!([]),
            json!({"profile_about": null}),
            json!({"comment_threshold": "3"}),
            json!({"comment_threshold": 3_000_000_000_i64}),
            json!({"blacklist_users": 1}),
            json!({"avatar_id": -1}),
            json!({"avatar_id": "123"}),
        ] {
            assert!(matches!(patch_form(&changes), Err(AsyncError::Invalid)));
        }
    }
}
