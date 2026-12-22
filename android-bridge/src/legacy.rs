use serde::Deserialize;
use serde_json::{Map, Value};

use crate::adapter::{Auth, SiteResult};
use crate::dispatch::Operation;
use crate::runtime::Bridge;
use crate::wire::{
    ErrorCode, PoolCategory, PoolOrder, PoolSearch, Scale, WireEnvelope, WireOp, WireValue,
};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct LegacyPoolSearch {
    name_matches: Option<String>,
    description_matches: Option<String>,
    category: Option<PoolCategory>,
    order: Option<PoolOrder>,
    page: Option<u32>,
    limit: Option<u32>,
}

#[derive(Deserialize)]
struct LegacySettingsUpdate {
    id: u64,
    changes: Map<String, Value>,
}

pub(crate) async fn request(
    bridge: &Bridge,
    site: &str,
    action: &str,
    arg: &str,
    page: i32,
    auth: Auth<'_>,
    limit: i32,
) -> Result<String, ErrorCode> {
    let op = parse(site, action, arg, page, limit, auth);
    match bridge
        .legacy_request(site, Operation::Legacy(op), auth)
        .await
    {
        WireEnvelope::Ok(WireValue::Avatar(url)) => Ok(url.unwrap_or_default()),
        WireEnvelope::Ok(value) => serde_json::to_string(&value).map_err(|_| ErrorCode::Decode),
        WireEnvelope::Err(error) => Err(error.code),
    }
}

fn parse(
    site: &str,
    action: &str,
    arg: &str,
    page: i32,
    limit: i32,
    auth: Auth<'_>,
) -> SiteResult<WireOp> {
    let number = |value: i32| u32::try_from(value).map_err(|_| ErrorCode::BadRequest);
    let id = |text: &str| text.parse::<u64>().map_err(|_| ErrorCode::BadRequest);
    let safe_only = action.ends_with("_safe");
    Ok(match action {
        "search" => WireOp::Search {
            tags: arg.to_owned(),
            page: number(page)?.max(1),
            limit: number(limit)?.max(1),
        },
        "popular" | "popular_safe" => {
            let (scale, date) = arg.split_once(':').ok_or(ErrorCode::BadRequest)?;
            let scale = match scale {
                "day" => Scale::Day,
                "week" => Scale::Week,
                "month" => Scale::Month,
                _ => return Err(ErrorCode::BadRequest.into()),
            };
            WireOp::Popular {
                scale,
                date: date.to_owned(),
                safe_only,
            }
        }
        "account_avatar" | "account_avatar_safe" => WireOp::AccountAvatar { safe_only },
        "avatars" | "avatars_safe" => WireOp::AvatarPreviews {
            ids: if site == "blep" {
                Vec::new()
            } else {
                from_json(arg)?
            },
            safe_only,
        },
        "tag_counts" => WireOp::TagCounts {
            tags: from_json(arg)?,
        },
        "post" => WireOp::Post { id: id(arg)? },
        "notes" => WireOp::Notes { post_id: id(arg)? },
        "pools" => {
            let LegacyPoolSearch {
                name_matches,
                description_matches,
                category,
                order,
                page: inner_page,
                limit: inner_limit,
            } = from_json(arg)?;
            let page = number(page)?;
            let limit = number(limit)?;
            if inner_page.is_some_and(|value| value != page)
                || inner_limit.is_some_and(|value| value != limit)
            {
                return Err(ErrorCode::BadRequest.into());
            }
            WireOp::Pools(PoolSearch {
                name_matches,
                description_matches,
                category,
                order,
                page,
                limit,
            })
        }
        "pool" => WireOp::Pool { id: id(arg)? },
        "comments" => WireOp::Comments {
            post_id: id(arg)?,
            page: number(page)?.max(1),
        },
        "create_comment" => {
            let (post_id, body) = arg.split_once(':').ok_or(ErrorCode::BadRequest)?;
            WireOp::CreateComment {
                post_id: id(post_id)?,
                body: body.to_owned(),
            }
        }
        "suggestions" => WireOp::Suggestions {
            prefix: arg.to_owned(),
        },
        "artist_suggestions" => WireOp::ArtistSuggestions {
            prefix: arg.to_owned(),
        },
        "settings" => WireOp::Settings,
        "save_settings" => {
            if auth.0.trim().is_empty() && auth.1.trim().is_empty() {
                return Err(ErrorCode::Auth.into());
            }
            let LegacySettingsUpdate { id, changes } = from_json(arg)?;
            WireOp::SaveSettings { id, changes }
        }
        "verify" | "identity" => WireOp::Verify,
        "favorites" => {
            let safe_only = match arg {
                "" => false,
                "safe" => true,
                _ => return Err(ErrorCode::BadRequest.into()),
            };
            WireOp::Favorites {
                page: number(page)?.max(1),
                limit: number(limit)?.max(1),
                safe_only,
            }
        }
        "favorite" | "unfavorite" => WireOp::SetFavorite {
            id: id(arg)?,
            enabled: action == "favorite",
        },
        _ => return Err(ErrorCode::BadRequest.into()),
    })
}

fn from_json<T: serde::de::DeserializeOwned>(json: &str) -> Result<T, ErrorCode> {
    serde_json::from_str(json).map_err(|_| ErrorCode::BadRequest)
}
