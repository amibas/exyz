use blep_api::{
    Auth as BlepAuth, Client as BlepClient, Error as BlepError, NoteQuery as BlepNoteQuery,
    PoolCategory as BlepPoolCategory, PoolOrder as BlepPoolOrder, PoolQuery as BlepPoolQuery,
    Post as BlepPost, PostPage as BlepPage, TagCategory as BlepTagCategory,
    TagOrder as BlepTagOrder, TagQuery as BlepTagQuery,
};
use e621_api::{
    Client as E621Client, Error as E621Error, NoteQuery as E621NoteQuery, Page as E621Page,
    PoolCategory as E621PoolCategory, PoolOrder as E621PoolOrder, PoolQuery as E621PoolQuery,
    PopularScale as E621Scale, Post as E621Post, TagCategory as E621TagCategory,
    TagOrder as E621TagOrder, TagQuery as E621TagQuery, VideoSource as E621VideoSource,
};
use jni::objects::{JObject, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;
use std::collections::BTreeMap;
use std::sync::LazyLock;

#[cfg(target_os = "android")]
const USER_AGENT: &str = env!("EXYZ_ANDROID_USER_AGENT");
#[cfg(not(target_os = "android"))]
const USER_AGENT: &str = concat!(
    "Exyz/",
    env!("CARGO_PKG_VERSION"),
    " (native Android client)"
);
const TAG_ORDER: [&str; 9] = [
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

static E621_CLIENT: LazyLock<Result<E621Client, E621Error>> =
    LazyLock::new(|| E621Client::new(USER_AGENT));
static BLEP_CLIENT: LazyLock<Result<BlepClient, BlepError>> =
    LazyLock::new(|| BlepClient::new(USER_AGENT));

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Site {
    E621,
    Blep,
}

impl Site {
    fn from_id(value: &str) -> Result<Self, &'static str> {
        match value {
            "e621" => Ok(Self::E621),
            "blep" => Ok(Self::Blep),
            _ => Err("bad_request"),
        }
    }
}

fn parse_auth<'a>(user: &'a str, key: &'a str) -> Result<Option<(&'a str, &'a str)>, &'static str> {
    match (user.trim().is_empty(), key.trim().is_empty()) {
        (true, true) => Ok(None),
        (false, false) => Ok(Some((user, key))),
        _ => Err("auth"),
    }
}

fn blep_auth<'a>(auth: Option<(&'a str, &'a str)>) -> Option<BlepAuth<'a>> {
    auth.map(|(username, api_key)| BlepAuth { username, api_key })
}

const ARTIST_SUGGESTION_LIMIT: u32 = 20;

fn normalized_artist_prefix(prefix: &str) -> Option<String> {
    let normalized = prefix
        .split_whitespace()
        .collect::<Vec<_>>()
        .join("_")
        .to_lowercase();
    let trimmed = normalized.trim_matches('*');
    (!trimmed.is_empty()).then(|| trimmed.to_string())
}

fn e621_artist_tag_query(prefix: &str) -> Option<E621TagQuery> {
    normalized_artist_prefix(prefix).map(|prefix| E621TagQuery {
        name_matches: Some(format!("{prefix}*")),
        category: Some(E621TagCategory::Artist),
        order: Some(E621TagOrder::Count),
        hide_empty: Some(true),
        limit: Some(ARTIST_SUGGESTION_LIMIT),
        ..Default::default()
    })
}

fn blep_artist_tag_query(prefix: &str) -> Option<BlepTagQuery> {
    normalized_artist_prefix(prefix).map(|prefix| BlepTagQuery {
        name_matches: Some(format!("{prefix}*")),
        category: Some(BlepTagCategory::Artist),
        order: Some(BlepTagOrder::Count),
        hide_empty: Some(true),
        limit: Some(ARTIST_SUGGESTION_LIMIT),
        ..Default::default()
    })
}

fn artist_names_json<I>(names: I) -> Result<String, &'static str>
where
    I: IntoIterator<Item = String>,
{
    to_json(&names.into_iter().collect::<Vec<String>>())
}

fn translate_e621(error: E621Error) -> &'static str {
    match error {
        E621Error::AuthenticationFailed => "auth",
        E621Error::Status { status } => match status {
            401 => "auth",
            403 => "denied",
            404 => "not_found",
            410 => "page_limit",
            400 | 412 | 422 => "bad_request",
            429 | 503 => "limited",
            _ => "network",
        },
        E621Error::RateLimited { .. } => "limited",
        E621Error::InvalidBaseUrl | E621Error::InvalidUserAgent | E621Error::RequestRejected => {
            "bad_request"
        }
        E621Error::Json { .. } => "decode",
        E621Error::Http { .. } | E621Error::Io(_) | E621Error::UploadRejected { .. } => "network",
    }
}

fn translate_blep(error: BlepError) -> &'static str {
    match error {
        BlepError::AuthenticationFailed => "auth",
        BlepError::RateLimited { .. } => "limited",
        BlepError::Status(status) => match status {
            401 => "auth",
            403 => "denied",
            404 => "not_found",
            410 => "page_limit",
            400 | 412 | 422 => "bad_request",
            429 | 503 => "limited",
            _ => "network",
        },
        BlepError::Invalid | BlepError::Rejected => "bad_request",
        BlepError::Decode(_) => "decode",
        BlepError::Network(_) | BlepError::Io(_) | BlepError::UploadRejected { .. } => "network",
    }
}

fn e621_client() -> Result<&'static E621Client, &'static str> {
    E621_CLIENT.as_ref().map_err(|_| "network")
}

fn blep_client() -> Result<&'static BlepClient, &'static str> {
    BLEP_CLIENT.as_ref().map_err(|_| "network")
}

fn page_u32(page: i32) -> Result<u32, &'static str> {
    u32::try_from(page).map_err(|_| "bad_request")
}

fn limit_u32(limit: i32) -> Result<u32, &'static str> {
    u32::try_from(limit).map_err(|_| "bad_request")
}

fn parse_id(arg: &str) -> Result<u64, &'static str> {
    arg.parse().map_err(|_| "bad_request")
}

fn parse_post_id(arg: &str) -> Result<u64, &'static str> {
    let id = parse_id(arg)?;
    (id > 0).then_some(id).ok_or("bad_request")
}

fn parse_popular(arg: &str) -> Result<(&str, &str), &'static str> {
    let (scale, date) = arg.split_once(':').ok_or("bad_request")?;
    if !matches!(scale, "day" | "week" | "month") {
        return Err("bad_request");
    }
    Ok((scale, date))
}

fn favorite_safe_arg(arg: &str) -> Result<bool, &'static str> {
    match arg {
        "" => Ok(false),
        "safe" => Ok(true),
        _ => Err("bad_request"),
    }
}

#[derive(serde::Deserialize, Default)]
#[serde(deny_unknown_fields)]
#[serde(default)]
struct PoolRequest {
    name_matches: Option<String>,
    description_matches: Option<String>,
    category: Option<String>,
    order: Option<String>,
    page: Option<i64>,
    limit: Option<i64>,
}

#[derive(serde::Serialize)]
struct PoolJson {
    id: u64,
    name: String,
    description: String,
    category: String,
    is_active: bool,
    post_count: u64,
    post_ids: Vec<u64>,
    created_at: Option<String>,
    updated_at: Option<String>,
    creator_name: Option<String>,
}

fn parse_pool_request(arg: &str, page: i32, limit: i32) -> Result<PoolRequest, &'static str> {
    let request: PoolRequest = serde_json::from_str(arg).map_err(|_| "bad_request")?;
    let page = u32::try_from(page).map_err(|_| "bad_request")?;
    if page == 0 || request.page.is_some_and(|value| value != i64::from(page)) {
        return Err("bad_request");
    }
    let limit = u32::try_from(limit).map_err(|_| "bad_request")?;
    if limit == 0 || request.limit.is_some_and(|value| value != i64::from(limit)) {
        return Err("bad_request");
    }
    Ok(request)
}

fn e621_pool_query(
    request: &PoolRequest,
    page: i32,
    limit: i32,
) -> Result<E621PoolQuery, &'static str> {
    Ok(E621PoolQuery {
        name_matches: request
            .name_matches
            .clone()
            .filter(|value| !value.trim().is_empty()),
        description_matches: request
            .description_matches
            .clone()
            .filter(|value| !value.trim().is_empty()),
        category: match request.category.as_deref() {
            None => None,
            Some("series") => Some(E621PoolCategory::Series),
            Some("collection") => Some(E621PoolCategory::Collection),
            _ => return Err("bad_request"),
        },
        order: match request.order.as_deref() {
            None => None,
            Some("name") => Some(E621PoolOrder::Name),
            Some("created_at") => Some(E621PoolOrder::CreatedAt),
            Some("updated_at") => Some(E621PoolOrder::UpdatedAt),
            Some("post_count") => Some(E621PoolOrder::PostCount),
            _ => return Err("bad_request"),
        },
        limit: Some(u32::try_from(limit).map_err(|_| "bad_request")?),
        page: E621Page::Number(u32::try_from(page).map_err(|_| "bad_request")?),
        ..Default::default()
    })
}

fn blep_pool_query(
    request: &PoolRequest,
    page: i32,
    limit: i32,
) -> Result<BlepPoolQuery, &'static str> {
    Ok(BlepPoolQuery {
        name_matches: request
            .name_matches
            .clone()
            .filter(|value| !value.trim().is_empty()),
        description_matches: request
            .description_matches
            .clone()
            .filter(|value| !value.trim().is_empty()),
        category: match request.category.as_deref() {
            None => None,
            Some("series") => Some(BlepPoolCategory::Series),
            Some("collection") => Some(BlepPoolCategory::Collection),
            _ => return Err("bad_request"),
        },
        order: match request.order.as_deref() {
            None => None,
            Some("name") => Some(BlepPoolOrder::Name),
            Some("created_at") => Some(BlepPoolOrder::CreatedAt),
            Some("updated_at") => Some(BlepPoolOrder::UpdatedAt),
            Some("post_count") => Some(BlepPoolOrder::PostCount),
            _ => return Err("bad_request"),
        },
        limit: Some(u32::try_from(limit).map_err(|_| "bad_request")?),
        page: BlepPage::Number(u32::try_from(page).map_err(|_| "bad_request")?),
        ..Default::default()
    })
}

fn e621_pool_json(pool: e621_api::Pool) -> PoolJson {
    PoolJson {
        id: pool.id,
        name: pool.name,
        description: pool.description,
        category: pool.category,
        is_active: pool.is_active,
        post_count: pool.post_count,
        post_ids: pool.post_ids,
        created_at: pool.created_at,
        updated_at: pool.updated_at,
        creator_name: pool.creator_name,
    }
}

fn blep_pool_json(pool: blep_api::Pool) -> PoolJson {
    PoolJson {
        id: pool.id,
        name: pool.name,
        description: pool.description,
        category: pool.category,
        is_active: pool.is_active,
        post_count: pool.post_count,
        post_ids: pool.post_ids,
        created_at: pool.created_at,
        updated_at: pool.updated_at,
        creator_name: pool.creator_name,
    }
}

#[derive(serde::Deserialize)]
struct SettingsUpdate {
    id: u64,
    changes: serde_json::Map<String, serde_json::Value>,
}

#[derive(serde::Serialize)]
struct IdentityJson {
    id: u64,
    name: String,
}

fn to_json<T: serde::Serialize>(value: &T) -> Result<String, &'static str> {
    serde_json::to_string(value).map_err(|_| "decode")
}

fn request(
    site: &str,
    action: &str,
    arg: &str,
    page: i32,
    user: &str,
    key: &str,
    limit: i32,
) -> Result<String, &'static str> {
    let site = Site::from_id(site)?;
    let auth = parse_auth(user, key)?;
    match site {
        Site::E621 => request_e621(action, arg, page, auth, limit),
        Site::Blep => request_blep(action, arg, page, auth, limit),
    }
}

fn request_e621(
    action: &str,
    arg: &str,
    page: i32,
    auth: Option<(&str, &str)>,
    limit: i32,
) -> Result<String, &'static str> {
    if action == "artist_suggestions" {
        let Some(query) = e621_artist_tag_query(arg) else {
            return Ok("[]".into());
        };
        let client = e621_client()?;
        let tags = client.tags(&query, auth).map_err(translate_e621)?;
        return artist_names_json(tags.into_iter().map(|tag| tag.name));
    }
    let client = e621_client()?;
    match action {
        "search" => {
            let posts = client
                .search(arg, page_u32(page)?, limit_u32(limit)?, auth)
                .map_err(translate_e621)?;
            to_json(&posts)
        }
        "popular" | "popular_safe" => {
            let (scale, date) = parse_popular(arg)?;
            let scale = match scale {
                "day" => E621Scale::Day,
                "week" => E621Scale::Week,
                _ => E621Scale::Month,
            };
            let posts = client
                .popular(date, scale, action == "popular_safe", auth)
                .map_err(translate_e621)?;
            to_json(&posts)
        }
        "account_avatar" | "account_avatar_safe" => {
            let auth = auth.ok_or("auth")?;
            let avatar = client
                .account_avatar(auth, action == "account_avatar_safe")
                .map_err(translate_e621)?;
            Ok(avatar.unwrap_or_default())
        }
        "avatars" | "avatars_safe" => {
            let ids: Vec<u64> = serde_json::from_str(arg).map_err(|_| "bad_request")?;
            let previews = client
                .avatar_previews(&ids, action == "avatars_safe")
                .map_err(translate_e621)?;
            to_json(&previews)
        }
        "tag_counts" => {
            let tags: Vec<String> = serde_json::from_str(arg).map_err(|_| "bad_request")?;
            let counts = client.tag_counts(&tags).map_err(translate_e621)?;
            to_json(&counts)
        }
        "post" => {
            let post = client.post(parse_id(arg)?, auth).map_err(translate_e621)?;
            to_json(&post)
        }
        "notes" => {
            let notes = client
                .notes(
                    &E621NoteQuery {
                        post_id: Some(parse_post_id(arg)?),
                        is_active: Some(true),
                        limit: Some(320),
                        ..Default::default()
                    },
                    auth,
                )
                .map_err(translate_e621)?;
            to_json(&notes)
        }
        "pools" => {
            let request = parse_pool_request(arg, page, limit)?;
            let query = e621_pool_query(&request, page, limit)?;
            let pools = client.pools(&query, auth).map_err(translate_e621)?;
            let pools: Vec<PoolJson> = pools.into_iter().map(e621_pool_json).collect();
            to_json(&pools)
        }
        "pool" => {
            let pool = client.pool(parse_id(arg)?, auth).map_err(translate_e621)?;
            to_json(&pool)
        }
        "comments" => {
            let post_id = parse_id(arg)?;
            let comments = client
                .comments(post_id, page_u32(page)?, 10, auth)
                .map_err(translate_e621)?;
            to_json(&comments)
        }
        "create_comment" => {
            let (id, body) = arg.split_once(':').ok_or("bad_request")?;
            let post_id = parse_id(id)?;
            let auth = auth.ok_or("auth")?;
            let comment = client
                .create_comment(post_id, body, auth)
                .map_err(translate_e621)?;
            to_json(&comment)
        }
        "suggestions" => {
            let suggestions = client.suggestions(arg).map_err(translate_e621)?;
            to_json(&suggestions)
        }
        "settings" => {
            let auth = auth.ok_or("auth")?;
            let settings = client.settings(auth).map_err(translate_e621)?;
            to_json(&settings)
        }
        "save_settings" => {
            let auth = auth.ok_or("auth")?;
            let SettingsUpdate { id, changes } =
                serde_json::from_str(arg).map_err(|_| "bad_request")?;
            let settings = client
                .update_settings(id, &serde_json::Value::Object(changes), auth)
                .map_err(translate_e621)?;
            to_json(&settings)
        }
        "verify" | "identity" => {
            let auth = auth.ok_or("auth")?;
            let settings = client.settings(auth).map_err(translate_e621)?;
            if settings.id == 0 || settings.name.eq_ignore_ascii_case("anonymous") {
                return Err("auth");
            }
            to_json(&IdentityJson {
                id: settings.id,
                name: settings.name,
            })
        }
        "favorites" => {
            let safe = favorite_safe_arg(arg)?;
            let auth = auth.ok_or("auth")?;
            let mut query = format!("fav:{}", auth.0);
            if safe {
                query.push_str(" rating:s");
            }
            let posts = client
                .search(&query, page_u32(page)?, limit_u32(limit)?, Some(auth))
                .map_err(translate_e621)?;
            to_json(&posts)
        }
        "favorite" | "unfavorite" => {
            let auth = auth.ok_or("auth")?;
            client
                .set_favorite(parse_id(arg)?, action == "favorite", auth)
                .map_err(translate_e621)?;
            Ok("{}".into())
        }
        _ => Err("bad_request"),
    }
}

fn request_blep(
    action: &str,
    arg: &str,
    page: i32,
    auth: Option<(&str, &str)>,
    limit: i32,
) -> Result<String, &'static str> {
    match action {
        "account_avatar" | "account_avatar_safe" | "avatars" | "avatars_safe" => {
            return Err("unsupported")
        }
        _ => {}
    }
    if action == "artist_suggestions" {
        let Some(query) = blep_artist_tag_query(arg) else {
            return Ok("[]".into());
        };
        let client = blep_client()?;
        let tags = client
            .tags(&query, blep_auth(auth))
            .map_err(translate_blep)?;
        return artist_names_json(tags.into_iter().map(|tag| tag.name));
    }
    let client = blep_client()?;
    match action {
        "search" => {
            let posts = client
                .search(arg, page_u32(page)?, limit_u32(limit)?, blep_auth(auth))
                .map_err(translate_blep)?;
            let posts: Vec<E621Post> = posts.into_iter().map(flatten_blep_post).collect();
            to_json(&posts)
        }
        "popular" | "popular_safe" => {
            let (scale, date) = parse_popular(arg)?;
            let scale = match scale {
                "day" => blep_api::PopularScale::Day,
                "week" => blep_api::PopularScale::Week,
                _ => blep_api::PopularScale::Month,
            };
            let posts = client
                .popular(date, scale, blep_auth(auth))
                .map_err(translate_blep)?;
            let mut posts: Vec<E621Post> = posts.into_iter().map(flatten_blep_post).collect();
            if action == "popular_safe" {
                posts.retain(|post| post.rating == "s");
            }
            to_json(&posts)
        }
        "tag_counts" => {
            let tags: Vec<String> = serde_json::from_str(arg).map_err(|_| "bad_request")?;
            let counts = client.tag_counts(&tags).map_err(translate_blep)?;
            to_json(&counts)
        }
        "post" => {
            let post = client
                .post(parse_id(arg)?, blep_auth(auth))
                .map_err(translate_blep)?;
            to_json(&flatten_blep_post(post))
        }
        "notes" => {
            let notes = client
                .notes(
                    &BlepNoteQuery {
                        post_id: Some(parse_post_id(arg)?),
                        is_active: Some(true),
                        limit: Some(320),
                        ..Default::default()
                    },
                    blep_auth(auth),
                )
                .map_err(translate_blep)?;
            to_json(&notes)
        }
        "pools" => {
            let request = parse_pool_request(arg, page, limit)?;
            let query = blep_pool_query(&request, page, limit)?;
            let pools = client
                .pools(&query, blep_auth(auth))
                .map_err(translate_blep)?;
            let pools: Vec<PoolJson> = pools.into_iter().map(blep_pool_json).collect();
            to_json(&pools)
        }
        "pool" => {
            let pool = client
                .pool(parse_id(arg)?, blep_auth(auth))
                .map_err(translate_blep)?;
            to_json(&pool)
        }
        "comments" => {
            let post_id = parse_id(arg)?;
            let comments = client
                .comments(post_id, page_u32(page)?, 10, blep_auth(auth))
                .map_err(translate_blep)?;
            let comments: Vec<e621_api::Comment> =
                comments.into_iter().map(flatten_blep_comment).collect();
            to_json(&comments)
        }
        "create_comment" => {
            let (id, body) = arg.split_once(':').ok_or("bad_request")?;
            let post_id = parse_id(id)?;
            let auth = auth.ok_or("auth")?;
            let comment = client
                .create_comment(
                    post_id,
                    body,
                    BlepAuth {
                        username: auth.0,
                        api_key: auth.1,
                    },
                )
                .map_err(translate_blep)?;
            to_json(&flatten_blep_comment(comment))
        }
        "suggestions" => {
            let suggestions = client.suggestions(arg, 20).map_err(translate_blep)?;
            let names: Vec<String> = suggestions.into_iter().map(|tag| tag.name).collect();
            to_json(&names)
        }
        "verify" | "identity" => {
            let auth = auth.ok_or("auth")?;
            let identity = client
                .verify(BlepAuth {
                    username: auth.0,
                    api_key: auth.1,
                })
                .map_err(translate_blep)?;
            to_json(&IdentityJson {
                id: identity.id,
                name: identity.name,
            })
        }
        "settings" => {
            let auth = blep_auth(auth).ok_or("auth")?;
            let settings = client.settings(auth).map_err(translate_blep)?;
            to_json(&settings)
        }
        "save_settings" => {
            let auth = blep_auth(auth).ok_or("auth")?;
            let SettingsUpdate { id, changes } =
                serde_json::from_str(arg).map_err(|_| "bad_request")?;
            let settings = client
                .update_settings(id, &serde_json::Value::Object(changes), auth)
                .map_err(translate_blep)?;
            to_json(&settings)
        }
        "favorites" => {
            let _ = favorite_safe_arg(arg)?;
            let auth = auth.ok_or("auth")?;
            let posts = client
                .favorites(
                    None,
                    page_u32(page)?,
                    limit_u32(limit)?,
                    Some(BlepAuth {
                        username: auth.0,
                        api_key: auth.1,
                    }),
                )
                .map_err(translate_blep)?;
            let posts: Vec<E621Post> = posts.into_iter().map(flatten_blep_post).collect();
            to_json(&posts)
        }
        "favorite" | "unfavorite" => {
            let auth = auth.ok_or("auth")?;
            client
                .set_favorite(
                    parse_id(arg)?,
                    action == "favorite",
                    BlepAuth {
                        username: auth.0,
                        api_key: auth.1,
                    },
                )
                .map_err(translate_blep)?;
            Ok("{}".into())
        }
        _ => Err("bad_request"),
    }
}

fn non_empty(value: Option<&str>) -> Option<&str> {
    value.filter(|text| !text.is_empty())
}

fn clamp_u32(value: u32) -> i32 {
    value.min(i32::MAX as u32) as i32
}

fn clamp_i64(value: i64) -> i32 {
    value.clamp(i32::MIN as i64, i32::MAX as i64) as i32
}

fn clamp_u64(value: u64) -> i32 {
    value.min(i32::MAX as u64) as i32
}

fn is_video_ext(ext: &str) -> bool {
    matches!(
        ext.to_ascii_lowercase().as_str(),
        "webm" | "mp4" | "mov" | "mkv" | "m4v"
    )
}

fn sample_height(key: &str) -> u64 {
    key.trim_end_matches(|c: char| !c.is_ascii_digit())
        .parse::<u64>()
        .ok()
        .unwrap_or(0)
}

fn sample_dimension(key: &str) -> Option<u32> {
    u32::try_from(sample_height(key)).ok()
}

fn media_url(media: Option<&blep_api::Media>) -> String {
    media
        .and_then(|media| {
            non_empty(media.url.as_deref()).or_else(|| non_empty(media.alt.as_deref()))
        })
        .unwrap_or("")
        .to_owned()
}

fn video_source(
    kind: &str,
    url: &str,
    width: Option<u32>,
    height: Option<u32>,
    codec: Option<&str>,
    size: Option<u64>,
) -> E621VideoSource {
    E621VideoSource {
        kind: kind.to_owned(),
        url: url.to_owned(),
        width: width.map(clamp_u32).unwrap_or(0),
        height: height.map(clamp_u32).unwrap_or(0),
        codec: codec.unwrap_or_default().to_owned(),
        size: size.unwrap_or(0),
    }
}

fn blep_video_url(original_url: &str, ext: &str, sample: Option<&blep_api::Media>) -> String {
    if let Some(alternates) = sample.and_then(|sample| sample.alternates.as_ref()) {
        if let Some(url) = alternates
            .variants
            .as_ref()
            .and_then(|variants| variants.get("mp4"))
            .and_then(|variant| variant.as_ref())
            .and_then(|variant| non_empty(variant.url.as_deref()))
        {
            return url.to_owned();
        }
        for key in ["720p", "480p"] {
            if let Some(url) = alternates
                .samples
                .as_ref()
                .and_then(|samples| samples.get(key))
                .and_then(|sample| sample.as_ref())
                .and_then(|sample| non_empty(sample.url.as_deref()))
            {
                return url.to_owned();
            }
        }
        if let Some(url) = alternates
            .original
            .as_ref()
            .and_then(|original| non_empty(original.url.as_deref()))
        {
            return url.to_owned();
        }
    }
    if is_video_ext(ext) && !original_url.is_empty() {
        return original_url.to_owned();
    }
    String::new()
}

fn blep_video_sources(
    file: Option<&blep_api::File>,
    sample: Option<&blep_api::Media>,
    original_url: &str,
    ext: &str,
) -> Vec<E621VideoSource> {
    let alternates = sample.and_then(|sample| sample.alternates.as_ref());
    let original_variant = alternates.and_then(|alternates| alternates.original.as_ref());
    let mut result = Vec::new();
    if is_video_ext(ext) || original_variant.is_some() {
        let url = original_variant
            .and_then(|variant| non_empty(variant.url.as_deref()))
            .map(str::to_owned)
            .or_else(|| non_empty(Some(original_url)).map(str::to_owned));
        if let Some(url) = url.as_deref() {
            let width = original_variant
                .and_then(|variant| variant.width)
                .or_else(|| file.map(|file| file.width));
            let height = original_variant
                .and_then(|variant| variant.height)
                .or_else(|| file.map(|file| file.height));
            let codec = original_variant
                .and_then(|variant| variant.codec.as_deref())
                .or_else(|| (!ext.is_empty()).then_some(ext));
            let size = original_variant
                .and_then(|variant| variant.size)
                .or_else(|| file.and_then(|file| file.size));
            result.push(video_source("original", url, width, height, codec, size));
        }
    }
    let Some(alternates) = alternates else {
        return result;
    };
    if let Some(variants) = &alternates.variants {
        for (kind, variant) in variants {
            let Some(variant) = variant.as_ref() else {
                continue;
            };
            let Some(url) = non_empty(variant.url.as_deref()) else {
                continue;
            };
            result.push(video_source(
                kind,
                url,
                variant.width,
                variant.height,
                variant.codec.as_deref(),
                variant.size,
            ));
        }
    }
    if let Some(samples) = &alternates.samples {
        let mut samples: Vec<_> = samples.iter().collect();
        samples.sort_by(|(a_key, a), (b_key, b)| {
            let a_height = a
                .as_ref()
                .and_then(|sample| sample.height)
                .map(u64::from)
                .unwrap_or_else(|| sample_height(a_key));
            let b_height = b
                .as_ref()
                .and_then(|sample| sample.height)
                .map(u64::from)
                .unwrap_or_else(|| sample_height(b_key));
            b_height.cmp(&a_height).then_with(|| a_key.cmp(b_key))
        });
        for (kind, sample) in samples {
            let Some(sample) = sample.as_ref() else {
                continue;
            };
            let Some(url) = non_empty(sample.url.as_deref()) else {
                continue;
            };
            result.push(video_source(
                kind,
                url,
                sample.width.or_else(|| sample_dimension(kind)),
                sample.height.or_else(|| sample_dimension(kind)),
                sample.codec.as_deref(),
                sample.size,
            ));
        }
    }
    result
}

fn flatten_tags(tags: BTreeMap<String, Vec<String>>) -> (Vec<String>, Vec<(String, usize)>) {
    let mut tags = tags;
    let mut result = Vec::new();
    let mut groups = Vec::new();
    let mut append = |category: String, list: Vec<String>| {
        let start = result.len();
        result.extend(list.into_iter().filter(|tag| !tag.is_empty()));
        if result.len() > start {
            groups.push((category, result.len() - start));
        }
    };
    for key in TAG_ORDER {
        if let Some(list) = tags.remove(key) {
            append(key.to_owned(), list);
        }
    }
    for (category, list) in tags {
        append(category, list);
    }
    (result, groups)
}

fn flatten_blep_post(post: BlepPost) -> E621Post {
    let BlepPost {
        id,
        file,
        preview,
        sample,
        tags,
        score,
        fav_count,
        rating,
        pools,
        relationships,
        uploader_id,
        uploader_name,
        description,
        is_favorited,
        has_notes,
        ..
    } = post;
    let ext = file
        .as_ref()
        .map(|file| file.ext.as_str())
        .unwrap_or_default();
    let original_url = file
        .as_ref()
        .and_then(|file| non_empty(file.url.as_deref()))
        .unwrap_or_default()
        .to_owned();
    let preview_url = media_url(preview.as_ref());
    let sample_url = match sample.as_ref() {
        Some(sample) if sample.has != Some(false) => non_empty(sample.url.as_deref())
            .or_else(|| non_empty(sample.alt.as_deref()))
            .unwrap_or("")
            .to_owned(),
        _ => String::new(),
    };
    let video = blep_video_url(&original_url, ext, sample.as_ref());
    let video_sources = blep_video_sources(file.as_ref(), sample.as_ref(), &original_url, ext);
    let artists = tags
        .get("artist")
        .map(|list| list.iter().filter(|tag| !tag.is_empty()).cloned().collect())
        .unwrap_or_default();
    let (tags, tag_groups) = flatten_tags(tags);
    E621Post {
        id,
        uploader_id: uploader_id.unwrap_or_default(),
        uploader_name: uploader_name.unwrap_or_default(),
        preview: preview_url,
        sample: sample_url,
        original: original_url,
        video,
        video_sources,
        ext: ext.to_owned(),
        width: file.as_ref().map(|file| clamp_u32(file.width)).unwrap_or(0),
        height: file
            .as_ref()
            .map(|file| clamp_u32(file.height))
            .unwrap_or(0),
        score: clamp_i64(score.total),
        favorites: clamp_u64(fav_count),
        rating,
        artists,
        tags,
        tag_groups,
        description: description.unwrap_or_default(),
        favorited: is_favorited,
        pool_ids: pools,
        parent_id: relationships.parent_id,
        child_ids: relationships.children,
        has_notes,
    }
}

fn flatten_blep_comment(comment: blep_api::Comment) -> e621_api::Comment {
    e621_api::Comment {
        id: comment.id,
        post_id: comment.post_id,
        creator_id: comment.creator_id,
        creator_name: comment.creator_name,
        created_at: comment.created_at,
        score: clamp_i64(comment.score),
        is_hidden: comment.is_hidden,
        body: comment.body.unwrap_or_default(),
        updated_at: comment.updated_at,
        updater_id: comment.updater_id,
        updater_name: comment.updater_name,
        do_not_bump_post: comment.do_not_bump_post,
        is_sticky: comment.is_sticky,
        warning_type: comment.warning_type,
        warning_user_id: comment.warning_user_id,
        vote: comment.vote,
    }
}

#[no_mangle]
pub extern "system" fn Java_net_exyz_app_Native_request(
    mut env: JNIEnv,
    _this: JObject,
    site: JString,
    action: JString,
    arg: JString,
    page: jint,
    username: JString,
    key: JString,
    limit: jint,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let mut read = |value: &JString| {
            env.get_string(value)
                .map(String::from)
                .map_err(|_| "bad_request")
        };
        let json = request(
            &read(&site)?,
            &read(&action)?,
            &read(&arg)?,
            page,
            &read(&username)?,
            &read(&key)?,
            limit,
        )?;
        env.new_string(json)
            .map(|s| s.into_raw())
            .map_err(|_| "decode")
    }))
    .unwrap_or(Err("decode"));
    result.unwrap_or_else(|message| {
        if !env.exception_check().unwrap_or(true) {
            let _ = env.throw_new("java/io/IOException", message);
        }
        std::ptr::null_mut()
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use blep_api::Comment as BlepComment;

    fn parse_blep_post(json: &str) -> BlepPost {
        serde_json::from_str(json).unwrap()
    }

    #[test]
    fn artist_suggestions_blank_input_returns_empty_json_without_network() {
        for site in ["e621", "blep"] {
            for arg in ["", "   ", "\t\n", "*", " ** "] {
                assert_eq!(
                    request(site, "artist_suggestions", arg, 0, "", "", 0),
                    Ok("[]".into()),
                    "{site} {arg:?}"
                );
            }
        }
    }

    #[test]
    fn artist_suggestions_reject_partial_credentials_for_both_sites() {
        for site in ["e621", "blep"] {
            assert_eq!(
                request(site, "artist_suggestions", "cat", 0, "user", "", 0),
                Err("auth"),
                "{site} missing key"
            );
            assert_eq!(
                request(site, "artist_suggestions", "cat", 0, "", "key", 0),
                Err("auth"),
                "{site} missing user"
            );
        }
    }

    #[test]
    fn artist_tag_queries_request_artist_category_by_post_count() {
        let e621 = e621_artist_tag_query("  KuPu Star  ").unwrap();
        assert_eq!(e621.name_matches.as_deref(), Some("kupu_star*"));
        assert_eq!(e621.category, Some(e621_api::TagCategory::Artist));
        assert_eq!(e621.order, Some(e621_api::TagOrder::Count));
        assert_eq!(e621.hide_empty, Some(true));
        assert_eq!(e621.limit, Some(20));

        let blep = blep_artist_tag_query("*Fox*").unwrap();
        assert_eq!(blep.name_matches.as_deref(), Some("fox*"));
        assert_eq!(blep.category, Some(blep_api::TagCategory::Artist));
        assert_eq!(blep.order, Some(blep_api::TagOrder::Count));
        assert_eq!(blep.hide_empty, Some(true));
        assert_eq!(blep.limit, Some(20));

        let multi = blep_artist_tag_query("two  words").unwrap();
        assert_eq!(multi.name_matches.as_deref(), Some("two_words*"));
        assert!(e621_artist_tag_query("   ").is_none());
        assert!(blep_artist_tag_query("**").is_none());
    }

    #[test]
    fn artist_suggestion_names_serialize_as_json_string_array() {
        let raw = artist_names_json(["artist_one".to_string(), "artist_two".to_string()]);
        assert_eq!(raw, Ok(r#"["artist_one","artist_two"]"#.into()));
        assert_eq!(artist_names_json(std::iter::empty()), Ok("[]".into()));
    }

    #[test]
    fn site_dispatch_is_explicit_and_validated() {
        assert_eq!(Site::from_id("e621"), Ok(Site::E621));
        assert_eq!(Site::from_id("blep"), Ok(Site::Blep));
        assert_eq!(Site::from_id(""), Err("bad_request"));
        assert_eq!(Site::from_id("E621"), Err("bad_request"));
        assert_eq!(Site::from_id("other"), Err("bad_request"));
        assert_eq!(
            request("other", "search", "", 1, "user", "key", 10),
            Err("bad_request")
        );
    }

    #[test]
    fn auth_parsing_requires_both_or_neither_credential() {
        assert_eq!(parse_auth("", ""), Ok(None));
        assert_eq!(parse_auth(" ", ""), Ok(None));
        assert_eq!(parse_auth("user", "key"), Ok(Some(("user", "key"))));
        assert_eq!(parse_auth("user", ""), Err("auth"));
        assert_eq!(parse_auth("", "key"), Err("auth"));
        assert_eq!(request("e621", "favorites", "", 1, "", "", 10), Err("auth"));
        assert_eq!(
            request("blep", "favorites", "", 1, "user", "", 10),
            Err("auth")
        );
    }

    #[test]
    fn notes_validate_positive_ids_and_auth_for_both_sites() {
        for site in ["e621", "blep"] {
            for arg in ["", "abc", "0", "-1"] {
                assert_eq!(
                    request(site, "notes", arg, 0, "", "", 0),
                    Err("bad_request"),
                    "{site} {arg}"
                );
            }
            assert_eq!(request(site, "notes", "1", 0, "user", "", 0), Err("auth"));
            assert_eq!(request(site, "notes", "1", 0, "", "key", 0), Err("auth"));
        }
    }

    #[test]
    fn pools_validate_payload_and_normalize_fields() {
        let valid = r#"{"name_matches":"comic","category":"series","order":"updated_at","page":2,"limit":20}"#;
        let request = parse_pool_request(valid, 2, 20).unwrap();
        assert_eq!(request.name_matches.as_deref(), Some("comic"));
        assert_eq!(
            e621_pool_query(&request, 2, 20).unwrap().page,
            E621Page::Number(2)
        );
        assert_eq!(
            blep_pool_query(&request, 2, 20).unwrap().page,
            BlepPage::Number(2)
        );
        assert!(parse_pool_request("{", 1, 20).is_err());
        let invalid_category: PoolRequest =
            serde_json::from_str(r#"{"category":"other"}"#).unwrap();
        assert!(e621_pool_query(&invalid_category, 1, 20).is_err());
        let invalid_order: PoolRequest = serde_json::from_str(r#"{"order":"score"}"#).unwrap();
        assert!(blep_pool_query(&invalid_order, 1, 20).is_err());
        let blank_category: PoolRequest = serde_json::from_str(r#"{"category":""}"#).unwrap();
        assert!(e621_pool_query(&blank_category, 1, 20).is_err());
        let blank_order: PoolRequest = serde_json::from_str(r#"{"order":""}"#).unwrap();
        assert!(blep_pool_query(&blank_order, 1, 20).is_err());
        assert!(parse_pool_request(r#"{"page":0}"#, 1, 20).is_err());
        assert!(parse_pool_request(r#"{"page":1}"#, 2, 20).is_err());
        assert!(parse_pool_request(r#"{"limit":10}"#, 1, 20).is_err());
        let value = serde_json::to_value(e621_pool_json(e621_api::Pool {
            id: 9,
            name: "a_b".into(),
            description: "desc".into(),
            category: "series".into(),
            is_active: true,
            post_count: 2,
            post_ids: vec![4, 5],
            created_at: None,
            updated_at: None,
            creator_id: Some(7),
            creator_name: Some("artist".into()),
        }))
        .unwrap();
        assert_eq!(value["post_ids"], serde_json::json!([4, 5]));
        assert!(value.get("creator_id").is_none());

        let blep = serde_json::to_value(blep_pool_json(blep_api::Pool {
            id: 12,
            name: "b_c".into(),
            creator_id: Some(34),
            description: "blep desc".into(),
            is_active: false,
            post_ids: vec![7, 8],
            created_at: Some("2026-01-02T03:04:05Z".into()),
            updated_at: None,
            category: "collection".into(),
            creator_name: Some("artist".into()),
            post_count: 2,
        }))
        .unwrap();
        assert_eq!(
            blep,
            serde_json::json!({
                "id": 12,
                "name": "b_c",
                "description": "blep desc",
                "category": "collection",
                "is_active": false,
                "post_count": 2,
                "post_ids": [7, 8],
                "created_at": "2026-01-02T03:04:05Z",
                "updated_at": null,
                "creator_name": "artist",
            })
        );
    }

    #[test]
    fn pool_requests_reject_invalid_arguments_and_auth_without_network() {
        for site in ["e621", "blep"] {
            assert_eq!(
                request(site, "pools", "{", 1, "", "", 20),
                Err("bad_request"),
                "{site} malformed"
            );
            assert_eq!(
                request(site, "pools", r#"{"page":0}"#, 1, "", "", 20),
                Err("bad_request"),
                "{site} page"
            );
            assert_eq!(
                request(site, "pools", r#"{"category":"other"}"#, 1, "", "", 20),
                Err("bad_request"),
                "{site} category"
            );
            assert_eq!(
                request(site, "pools", r#"{"order":"score"}"#, 1, "", "", 20),
                Err("bad_request"),
                "{site} order"
            );
            assert_eq!(
                request(site, "pools", r#"{}"#, 1, "user", "", 20),
                Err("auth"),
                "{site} missing key"
            );
            assert_eq!(
                request(site, "pools", r#"{}"#, 1, "", "key", 20),
                Err("auth"),
                "{site} missing user"
            );
        }
        assert_eq!(
            request("e621", "pools", r#"{"page":1}"#, 2, "", "", 20),
            Err("bad_request")
        );
        assert_eq!(
            request("blep", "pools", r#"{"limit":10}"#, 1, "", "", 20),
            Err("bad_request")
        );
    }

    #[test]
    fn note_json_preserves_optional_creator_name() {
        let raw = r#"{"id":1,"post_id":2,"x":0,"y":0,"width":1,"height":1,"body":"body","creator_name":null}"#;
        let e621: e621_api::Note = serde_json::from_str(raw).unwrap();
        let blep: blep_api::Note = serde_json::from_str(raw).unwrap();
        assert_eq!(e621.creator_name, None);
        assert_eq!(blep.creator_name, None);
        let raw = raw.replace("null", "\"translator\"");
        assert_eq!(
            serde_json::from_str::<e621_api::Note>(&raw)
                .unwrap()
                .creator_name
                .as_deref(),
            Some("translator")
        );
        assert_eq!(
            serde_json::from_str::<blep_api::Note>(&raw)
                .unwrap()
                .creator_name
                .as_deref(),
            Some("translator")
        );
    }

    #[test]
    fn unsupported_blep_operations_are_rejected_without_network() {
        for action in [
            "account_avatar",
            "account_avatar_safe",
            "avatars",
            "avatars_safe",
        ] {
            assert_eq!(
                request("blep", action, "", 0, "", "", 0),
                Err("unsupported"),
                "{action}"
            );
        }
        assert_eq!(
            request("blep", "favorites", "other", 1, "user", "key", 10),
            Err("bad_request")
        );
    }

    #[test]
    fn settings_require_auth_and_a_valid_update_object() {
        for site in ["e621", "blep"] {
            assert_eq!(request(site, "settings", "", 0, "", "", 0), Err("auth"));
            assert_eq!(
                request(site, "save_settings", "", 0, "", "", 0),
                Err("auth")
            );
            for invalid in [r#"{"id":1,"changes":[]}"#, r#"{"changes":{}}"#] {
                assert_eq!(
                    request(site, "save_settings", invalid, 0, "user", "key", 0),
                    Err("bad_request")
                );
            }
        }
    }

    #[test]
    fn status_errors_map_to_android_messages() {
        assert_eq!(translate_e621(E621Error::Status { status: 401 }), "auth");
        assert_eq!(translate_e621(E621Error::Status { status: 403 }), "denied");
        assert_eq!(
            translate_e621(E621Error::Status { status: 404 }),
            "not_found"
        );
        assert_eq!(
            translate_e621(E621Error::Status { status: 410 }),
            "page_limit"
        );
        assert_eq!(
            translate_e621(E621Error::Status { status: 422 }),
            "bad_request"
        );
        assert_eq!(translate_e621(E621Error::Status { status: 429 }), "limited");
        assert_eq!(translate_e621(E621Error::RequestRejected), "bad_request");
        assert_eq!(
            translate_e621(E621Error::Json {
                kind: "syntax error"
            }),
            "decode"
        );
        assert_eq!(translate_blep(BlepError::AuthenticationFailed), "auth");
        assert_eq!(translate_blep(BlepError::Status(404)), "not_found");
        assert_eq!(translate_blep(BlepError::Status(503)), "limited");
        assert_eq!(translate_blep(BlepError::Invalid), "bad_request");
        assert_eq!(translate_blep(BlepError::Rejected), "bad_request");
        assert_eq!(
            translate_blep(BlepError::Decode(
                serde_json::from_str::<u8>("x").unwrap_err()
            )),
            "decode"
        );
    }

    #[test]
    fn blep_null_media_and_relationships_flatten_to_android_shape() {
        let post = parse_blep_post(
            r#"{
                "id": 9,
                "file": null,
                "preview": null,
                "sample": null,
                "tags": null,
                "relationships": null,
                "description": null,
                "uploader_id": null,
                "uploader_name": null
            }"#,
        );
        let flat = flatten_blep_post(post);
        assert_eq!(flat.id, 9);
        assert_eq!(flat.preview, "");
        assert_eq!(flat.sample, "");
        assert_eq!(flat.original, "");
        assert_eq!(flat.video, "");
        assert!(flat.video_sources.is_empty());
        assert_eq!(flat.ext, "");
        assert_eq!(flat.width, 0);
        assert_eq!(flat.height, 0);
        assert_eq!(flat.score, 0);
        assert_eq!(flat.favorites, 0);
        assert_eq!(flat.rating, "");
        assert!(flat.artists.is_empty());
        assert!(flat.tags.is_empty());
        assert!(flat.tag_groups.is_empty());
        assert_eq!(flat.description, "");
        assert!(!flat.favorited);
        assert!(!flat.has_notes);
        assert!(flat.pool_ids.is_empty());
        assert_eq!(flat.parent_id, None);
        assert!(flat.child_ids.is_empty());

        let value = serde_json::to_value(&flat).unwrap();
        assert!(value.get("pool_ids").unwrap().is_array());
        assert!(value.get("parent_id").unwrap().is_null());
        assert!(value.get("child_ids").unwrap().is_array());
        assert_eq!(value["tag_groups"], serde_json::json!([]));
        assert_eq!(value["artists"], serde_json::json!([]));
    }

    #[test]
    fn blep_post_flattens_media_tags_relationships_and_counts() {
        let post = parse_blep_post(
            r#"{
                "id": 200513,
                "file": {"width": 2560, "height": 1440, "ext": "png", "size": 4443117, "md5": "f01bd46b0317a065bac4b3a8131e257a", "url": "https://cdn.blep.art/data/f0/1b/f01bd46b0317a065bac4b3a8131e257a.png"},
                "preview": {"width": 455, "height": 256, "url": "https://cdn.blep.art/data/preview/f0/1b/f01bd46b0317a065bac4b3a8131e257a.jpg", "alt": "https://cdn.blep.art/data/preview/f0/1b/f01bd46b0317a065bac4b3a8131e257a.webp"},
                "sample": {"has": true, "width": 1511, "height": 850, "url": "https://cdn.blep.art/data/sample/f0/1b/f01bd46b0317a065bac4b3a8131e257a.jpg", "alt": "https://cdn.blep.art/data/sample/f0/1b/f01bd46b0317a065bac4b3a8131e257a.webp", "alternates": {}},
                "score": {"up": 9, "down": 0, "total": 9},
                "tags": {
                    "general": ["fluffy", "", "solo"],
                    "artist": ["commander_(director)"],
                    "species": ["fox"],
                    "meta": ["hi_res"],
                    "lore": null,
                    "unknown": ["extra", null]
                },
                "rating": "s",
                "fav_count": 14,
                "pools": [12, 34],
                "relationships": {"parent_id": 11, "children": [22, 33]},
                "uploader_id": 173,
                "uploader_name": "Commander",
                "description": "hello",
                "is_favorited": true,
                "has_notes": true
            }"#,
        );
        let flat = flatten_blep_post(post);
        assert_eq!(flat.id, 200513);
        assert_eq!(flat.uploader_id, 173);
        assert_eq!(flat.uploader_name, "Commander");
        assert_eq!(
            flat.preview,
            "https://cdn.blep.art/data/preview/f0/1b/f01bd46b0317a065bac4b3a8131e257a.jpg"
        );
        assert_eq!(
            flat.sample,
            "https://cdn.blep.art/data/sample/f0/1b/f01bd46b0317a065bac4b3a8131e257a.jpg"
        );
        assert_eq!(
            flat.original,
            "https://cdn.blep.art/data/f0/1b/f01bd46b0317a065bac4b3a8131e257a.png"
        );
        assert_eq!(flat.video, "");
        assert!(flat.video_sources.is_empty());
        assert_eq!(flat.ext, "png");
        assert_eq!(flat.width, 2560);
        assert_eq!(flat.height, 1440);
        assert_eq!(flat.score, 9);
        assert_eq!(flat.favorites, 14);
        assert_eq!(flat.rating, "s");
        assert_eq!(flat.artists, vec!["commander_(director)"]);
        assert_eq!(
            flat.tags,
            vec![
                "fluffy",
                "solo",
                "commander_(director)",
                "fox",
                "hi_res",
                "extra"
            ]
        );
        assert_eq!(
            flat.tag_groups,
            vec![
                ("general".to_owned(), 2),
                ("artist".to_owned(), 1),
                ("species".to_owned(), 1),
                ("meta".to_owned(), 1),
                ("unknown".to_owned(), 1),
            ]
        );
        assert_eq!(flat.description, "hello");
        assert!(flat.favorited);
        assert!(flat.has_notes);
        assert_eq!(flat.pool_ids, vec![12, 34]);
        assert_eq!(flat.parent_id, Some(11));
        assert_eq!(flat.child_ids, vec![22, 33]);
    }

    #[test]
    fn blep_media_uses_provided_preview_but_respects_missing_original() {
        let post = parse_blep_post(
            r#"{
                "id": 42,
                "file": {"width": 100, "height": 50, "ext": "gif", "md5": "abcdef0123456789abcdef0123456789", "url": null},
                "preview": {"url": null, "alt": "https://cdn.blep.art/preview.webp"},
                "sample": {"has": false, "url": "https://cdn.blep.art/sample.jpg"}
            }"#,
        );
        let flat = flatten_blep_post(post);
        assert_eq!(flat.preview, "https://cdn.blep.art/preview.webp");
        assert_eq!(flat.sample, "");
        assert_eq!(flat.original, "");
    }

    #[test]
    fn blep_video_post_maps_alternates_to_video_and_sources() {
        let post = parse_blep_post(
            r#"{
                "id": 200336,
                "file": {"width": 1280, "height": 720, "ext": "webm", "size": 2509017, "md5": "ded327046fc7215b36e89426ce701a63", "url": "https://cdn.blep.art/data/de/d3/ded327046fc7215b36e89426ce701a63.webm"},
                "preview": {"url": "https://cdn.blep.art/data/preview/de/d3/ded327046fc7215b36e89426ce701a63.jpg"},
                "sample": {
                    "has": true,
                    "url": "https://cdn.blep.art/data/sample/de/d3/ded327046fc7215b36e89426ce701a63.jpg",
                    "alternates": {
                        "has": true,
                        "original": {"codec": "vp9", "size": 2509017, "width": 1280, "height": 720, "url": "https://cdn.blep.art/data/de/d3/ded327046fc7215b36e89426ce701a63.webm"},
                        "variants": {"mp4": {"codec": "h264", "size": 2106267, "width": 1280, "height": 720, "url": "https://cdn.blep.art/alt.mp4"}},
                        "samples": {
                            "480p": {"codec": "h264", "size": 100, "width": 854, "height": 480, "url": "https://cdn.blep.art/480.mp4"},
                            "720p": {"codec": "h264", "size": 200, "width": 1280, "height": 720, "url": "https://cdn.blep.art/720.mp4"}
                        }
                    }
                }
            }"#,
        );
        let flat = flatten_blep_post(post);
        assert_eq!(flat.video, "https://cdn.blep.art/alt.mp4");
        let kinds: Vec<&str> = flat
            .video_sources
            .iter()
            .map(|source| source.kind.as_str())
            .collect();
        assert_eq!(kinds, vec!["original", "mp4", "720p", "480p"]);
        assert_eq!(
            flat.video_sources[0].url,
            "https://cdn.blep.art/data/de/d3/ded327046fc7215b36e89426ce701a63.webm"
        );
        assert_eq!(flat.video_sources[0].codec, "vp9");
        assert_eq!(flat.video_sources[0].size, 2509017);
        assert_eq!(flat.video_sources[2].height, 720);
        assert_eq!(flat.video_sources[3].height, 480);
        assert_eq!(flat.video_sources[2].codec, "h264");
    }

    #[test]
    fn blep_comment_normalizes_null_body_and_large_score() {
        let comment: BlepComment = serde_json::from_str(
            r#"{"id": 5, "post_id": 9, "creator_id": 7, "creator_name": "a", "created_at": "now", "score": 5000000000, "is_hidden": false, "body": null}"#,
        )
        .unwrap();
        let flat = flatten_blep_comment(comment);
        assert_eq!(flat.body, "");
        assert_eq!(flat.score, i32::MAX);
        let value = serde_json::to_value(&flat).unwrap();
        assert_eq!(value["body"], "");
        assert_eq!(value["is_hidden"], false);
        assert_eq!(value["creator_id"], 7);
    }

    #[test]
    fn identity_serializes_id_and_name() {
        let identity = IdentityJson {
            id: 12,
            name: "alice".into(),
        };
        assert_eq!(
            serde_json::to_value(&identity).unwrap(),
            serde_json::json!({"id": 12, "name": "alice"})
        );
        assert_eq!(request("e621", "verify", "", 0, "", "", 0), Err("auth"));
        assert_eq!(request("blep", "verify", "", 0, "", "", 0), Err("auth"));
    }
}
