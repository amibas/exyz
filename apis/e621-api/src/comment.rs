use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Comment {
    pub id: u64,
    pub post_id: u64,
    #[serde(default)]
    pub creator_id: u64,
    pub creator_name: String,
    pub created_at: String,
    pub score: i32,
    pub is_hidden: bool,
    #[serde(default)]
    pub body: String,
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
