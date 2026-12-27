use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::client::parse_json;
use crate::error::AsyncError;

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
    let raw: RawAccountSettings = parse_json(body)?;
    let Some(id) = raw.id else {
        return Err(AsyncError::AuthenticationFailed);
    };
    let name = raw.name.unwrap_or_default();
    if name.eq_ignore_ascii_case("anonymous") {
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
        enable_safe_mode: raw.enable_safe_mode.unwrap_or(false),
        comment_threshold: raw.comment_threshold.unwrap_or(0),
        hide_comments: raw.hide_comments.unwrap_or(false),
        description_collapsed_initially: raw.description_collapsed_initially.unwrap_or(false),
        show_post_statistics: raw.show_post_statistics.unwrap_or(false),
    })
}

/// Build form fields for changed, whitelisted preferences only.
/// Unknown keys (including `id` and `name`) are ignored. A null or zero
/// `avatar_id` sends `0`, which clears the avatar server-side.
pub(crate) fn patch_form(changes: &Value) -> Result<Vec<(String, String)>, AsyncError> {
    let object = changes.as_object().ok_or(AsyncError::RequestRejected)?;
    let mut form = Vec::new();
    for field in PATCH_FIELDS {
        let Some(value) = object.get(field) else {
            continue;
        };
        let encoded = match field {
            "profile_about" | "profile_artinfo" | "blacklisted_tags" => value
                .as_str()
                .ok_or(AsyncError::RequestRejected)?
                .to_owned(),
            "blacklist_users"
            | "enable_safe_mode"
            | "hide_comments"
            | "description_collapsed_initially"
            | "show_post_statistics" => match value.as_bool().ok_or(AsyncError::RequestRejected)? {
                true => "true".to_owned(),
                false => "false".to_owned(),
            },
            "comment_threshold" => {
                let threshold = value.as_i64().ok_or(AsyncError::RequestRejected)?;
                i32::try_from(threshold)
                    .map_err(|_| AsyncError::RequestRejected)?
                    .to_string()
            }
            "avatar_id" => match value {
                Value::Null => "0".to_owned(),
                Value::Number(number) => number
                    .as_u64()
                    .ok_or(AsyncError::RequestRejected)?
                    .to_string(),
                _ => return Err(AsyncError::RequestRejected),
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
    }

    #[test]
    fn anonymous_or_missing_identity_is_rejected() {
        assert!(matches!(
            parse_account_settings(br#"{"id": null, "name": "anonymous"}"#),
            Err(AsyncError::AuthenticationFailed)
        ));
        assert!(matches!(
            parse_account_settings(br#"{"id": 7, "name": "Anonymous"}"#),
            Err(AsyncError::AuthenticationFailed)
        ));
    }

    #[test]
    fn patch_form_includes_only_changed_whitelisted_fields() {
        let changes = json!({
            "id": 999,
            "name": "renamed",
            "email": "evil@example.com",
            "is_admin": true,
            "profile_about": "hello",
            "blacklist_users": true,
            "comment_threshold": 3,
            "hide_comments": false,
            "description_collapsed_initially": true,
            "show_post_statistics": false,
            "enable_safe_mode": true,
            "blacklisted_tags": "bad_tag",
            "profile_artinfo": "art"
        });
        assert_eq!(
            patch_form(&changes).unwrap(),
            vec![
                ("user[profile_about]".to_string(), "hello".to_string()),
                ("user[profile_artinfo]".to_string(), "art".to_string()),
                ("user[blacklisted_tags]".to_string(), "bad_tag".to_string()),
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
    fn patch_form_drops_unchanged_unknown_and_identity_fields() {
        let changes = json!({"id": 1, "name": "x", "email": "x", "unknown": 1});
        assert!(patch_form(&changes).unwrap().is_empty());
    }

    #[test]
    fn avatar_clear_accepts_null_or_zero() {
        assert_eq!(
            patch_form(&json!({"avatar_id": null})).unwrap(),
            vec![("user[avatar_id]".to_string(), "0".to_string())]
        );
        assert_eq!(
            patch_form(&json!({"avatar_id": 0})).unwrap(),
            vec![("user[avatar_id]".to_string(), "0".to_string())]
        );
        assert_eq!(
            patch_form(&json!({"avatar_id": 123})).unwrap(),
            vec![("user[avatar_id]".to_string(), "123".to_string())]
        );
    }

    #[test]
    fn patch_form_rejects_non_object_and_invalid_typed_values() {
        assert!(matches!(
            patch_form(&json!([])),
            Err(AsyncError::RequestRejected)
        ));
        assert!(matches!(
            patch_form(&json!({"profile_about": null})),
            Err(AsyncError::RequestRejected)
        ));
        assert!(matches!(
            patch_form(&json!({"comment_threshold": "3"})),
            Err(AsyncError::RequestRejected)
        ));
        assert!(matches!(
            patch_form(&json!({"blacklist_users": 1})),
            Err(AsyncError::RequestRejected)
        ));
        assert!(matches!(
            patch_form(&json!({"avatar_id": -1})),
            Err(AsyncError::RequestRejected)
        ));
    }
}
