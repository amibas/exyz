use serde::{Deserialize, Serialize};

/// Pagination for e621 list endpoints. ID cursors use e621's ID order.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum Page {
    #[default]
    First,
    Number(u32),
    Before(u64),
    After(u64),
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

#[derive(Debug, Clone, Default)]
pub struct TagQuery {
    pub name_matches: Option<String>,
    pub category: Option<TagCategory>,
    pub order: Option<TagOrder>,
    pub hide_empty: Option<bool>,
    pub has_wiki: Option<bool>,
    pub has_artist: Option<bool>,
    pub page: Page,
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
    pub antecedent_categories: Option<Vec<TagCategory>>,
    pub consequent_categories: Option<Vec<TagCategory>>,
    pub creator_name: Option<String>,
    pub approver_name: Option<String>,
    pub status: Option<String>,
    pub order: Option<TagRelationOrder>,
    pub page: Page,
    pub limit: Option<u32>,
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
    pub page: Page,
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

#[derive(Debug, Clone, Default)]
pub struct PostFlagQuery {
    pub post_id: Option<u64>,
    pub creator_id: Option<u64>,
    pub creator_name: Option<String>,
    pub reason_matches: Option<String>,
    pub post_tags_match: Option<String>,
    pub is_resolved: Option<bool>,
    pub order: Option<String>,
    pub page: Page,
    pub limit: Option<u32>,
}

#[derive(Debug, Clone)]
pub struct PostFlagDraft {
    pub post_id: u64,
    pub reason_name: String,
    pub parent_id: Option<u64>,
    pub note: Option<String>,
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
    pub category: Option<String>,
    #[serde(default)]
    pub reason_name: Option<String>,
    #[serde(default)]
    pub needs_parent_id: bool,
    #[serde(default)]
    pub needs_staff_reason: bool,
    #[serde(rename = "type", default)]
    pub kind: Option<String>,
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
    pub locked_rating: Option<bool>,
    pub locked_tags: Option<String>,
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
