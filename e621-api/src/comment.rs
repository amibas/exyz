use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Comment {
    pub id: u64,
    pub post_id: u64,
    pub creator_id: u64,
    pub creator_name: String,
    pub created_at: String,
    pub score: i32,
    pub is_hidden: bool,
    #[serde(default)]
    pub body: String,
}
