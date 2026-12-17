use e621_api::{Client, PopularScale};
use jni::objects::{JObject, JString};
use jni::sys::{jint, jstring};
use jni::JNIEnv;
use std::sync::OnceLock;

static CLIENT: OnceLock<Result<Client, e621_api::Error>> = OnceLock::new();

fn translate(error: e621_api::Error) -> &'static str {
    match error.status() {
        Some(401) => "auth",
        Some(403) => "denied",
        Some(404) => "not_found",
        Some(410) => "page_limit",
        Some(400 | 422) => "bad_request",
        Some(429 | 503) => "limited",
        Some(_) => "network",
        None => "network",
    }
}

fn request(
    action: &str,
    arg: &str,
    page: i32,
    user: &str,
    key: &str,
    limit: i32,
) -> Result<String, &'static str> {
    let client = CLIENT
        .get_or_init(|| {
            Client::new(concat!(
                "Exyz/",
                env!("CARGO_PKG_VERSION"),
                " (native Android client)"
            ))
        })
        .as_ref()
        .map_err(|_| "network")?;
    let auth = match (user.is_empty(), key.is_empty()) {
        (true, true) => None,
        (false, false) => Some((user, key)),
        _ => return Err("auth"),
    };
    let required = || auth.ok_or("auth");
    match action {
        "search" => {
            let page = u32::try_from(page).map_err(|_| "bad_request")?;
            let limit = u32::try_from(limit).map_err(|_| "bad_request")?;
            let posts = client.search(arg, page, limit, auth).map_err(translate)?;
            serde_json::to_string(&posts)
        }
        "popular" | "popular_safe" => {
            let (scale, date) = arg.split_once(':').ok_or("bad_request")?;
            let scale = match scale {
                "day" => PopularScale::Day,
                "week" => PopularScale::Week,
                "month" => PopularScale::Month,
                _ => return Err("bad_request"),
            };
            let posts = client
                .popular(date, scale, action == "popular_safe", auth)
                .map_err(translate)?;
            serde_json::to_string(&posts)
        }
        "account_avatar" | "account_avatar_safe" => {
            let avatar = client
                .account_avatar(required()?, action == "account_avatar_safe")
                .map_err(translate)?;
            return Ok(avatar.unwrap_or_default());
        }
        "avatars" | "avatars_safe" => {
            let ids: Vec<u64> = serde_json::from_str(arg).map_err(|_| "bad_request")?;
            let previews = client
                .avatar_previews(&ids, action == "avatars_safe")
                .map_err(translate)?;
            serde_json::to_string(&previews)
        }
        "tag_counts" => {
            let tags: Vec<String> = serde_json::from_str(arg).map_err(|_| "bad_request")?;
            serde_json::to_string(&client.tag_counts(&tags).map_err(translate)?)
        }
        "post" => {
            let id = arg.parse().map_err(|_| "bad_request")?;
            serde_json::to_string(&client.post(id, auth).map_err(translate)?)
        }
        "pool" => {
            let id = arg.parse().map_err(|_| "bad_request")?;
            serde_json::to_string(&client.pool(id, auth).map_err(translate)?)
        }
        "comments" => {
            let post_id = arg.parse().map_err(|_| "bad_request")?;
            let page = u32::try_from(page).map_err(|_| "bad_request")?;
            let comments = client
                .comments(post_id, page, 10, auth)
                .map_err(translate)?;
            serde_json::to_string(&comments)
        }
        "create_comment" => {
            let (id, body) = arg.split_once(':').ok_or("bad_request")?;
            let post_id = id.parse().map_err(|_| "bad_request")?;
            let comment = client
                .create_comment(post_id, body, required()?)
                .map_err(translate)?;
            serde_json::to_string(&comment)
        }
        "suggestions" => serde_json::to_string(&client.suggestions(arg).map_err(translate)?),
        "settings" => {
            let settings = client.settings(required()?).map_err(translate)?;
            serde_json::to_string(&settings)
        }
        "save_settings" => {
            let payload: serde_json::Value =
                serde_json::from_str(arg).map_err(|_| "bad_request")?;
            let id = payload
                .get("id")
                .and_then(|value| value.as_u64())
                .ok_or("bad_request")?;
            let changes = payload
                .get("changes")
                .filter(|value| value.is_object())
                .ok_or("bad_request")?;
            let settings = client
                .update_settings(id, changes, required()?)
                .map_err(translate)?;
            serde_json::to_string(&settings)
        }
        "verify" => {
            client.verify(required()?).map_err(translate)?;
            return Ok("{}".into());
        }
        "favorite" | "unfavorite" => {
            let id = arg.parse().map_err(|_| "bad_request")?;
            client
                .set_favorite(id, action == "favorite", required()?)
                .map_err(translate)?;
            return Ok("{}".into());
        }
        _ => return Err("bad_request"),
    }
    .map_err(|_| "decode")
}

#[no_mangle]
pub extern "system" fn Java_net_exyz_app_Native_request(
    mut env: JNIEnv,
    _this: JObject,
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
