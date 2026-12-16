use std::sync::Arc;
use std::time::Duration;

use reqwest::blocking::{Client as HttpClient, RequestBuilder, Response};
use reqwest::header::{HeaderMap, HeaderValue, USER_AGENT};
use reqwest::redirect::Policy;
use serde::de::DeserializeOwned;
use serde::Deserialize;

use crate::error::Error;
use crate::limiter::RateLimiter;
use crate::post::{Post, RawPost};
use crate::settings::{parse_account_settings, patch_form, AccountSettings};
use crate::Comment;

const API_BASE: &str = "https://e621.net";

/// An e621 artwork pool with post IDs in the site's series order.
#[derive(Debug, serde::Deserialize, serde::Serialize)]
pub struct Pool {
    pub id: u64,
    pub name: String,
    pub post_ids: Vec<u64>,
}
const REQUEST_TIMEOUT: Duration = Duration::from_secs(30);
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
const RATE_INTERVAL: Duration = Duration::from_secs(1);
const MAX_SEARCH_LIMIT: u32 = 320;
const SUGGESTION_LIMIT: u32 = 20;

#[derive(Clone, Copy, Debug, serde::Serialize)]
#[serde(rename_all = "lowercase")]
pub enum PopularScale {
    Day,
    Week,
    Month,
}

#[derive(Clone)]
pub struct Client {
    http: HttpClient,
    limiter: Arc<RateLimiter>,
}

impl Client {
    pub fn new(user_agent: &str) -> Result<Client, Error> {
        let user_agent = user_agent.trim();
        if user_agent.is_empty() {
            return Err(Error::InvalidUserAgent);
        }
        let header_value =
            HeaderValue::from_bytes(user_agent.as_bytes()).map_err(|_| Error::InvalidUserAgent)?;

        let mut headers = HeaderMap::new();
        headers.insert(USER_AGENT, header_value);

        let http = HttpClient::builder()
            .default_headers(headers)
            .timeout(REQUEST_TIMEOUT)
            .connect_timeout(CONNECT_TIMEOUT)
            .redirect(Policy::none())
            .build()
            .map_err(map_reqwest_error)?;

        Ok(Client {
            http,
            limiter: Arc::new(RateLimiter::new(RATE_INTERVAL)),
        })
    }

    pub fn search(
        &self,
        tags: &str,
        page: u32,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, Error> {
        let page = page.max(1);
        let limit = limit.clamp(1, MAX_SEARCH_LIMIT);
        let page_s = page.to_string();
        let limit_s = limit.to_string();
        let query = [
            ("tags", tags),
            ("page", page_s.as_str()),
            ("limit", limit_s.as_str()),
            ("mode", "extended"),
            ("v2", "true"),
        ];

        let request = self
            .http
            .get(format!("{API_BASE}/posts.json"))
            .query(&query);
        self.post_list(with_auth(request, auth))
    }

    /// The site's single calendar leaderboard containing the given YYYY-MM-DD date.
    /// Safe boards use e926; e621 credentials never leave the e621 origin.
    pub fn popular(
        &self,
        date: &str,
        scale: PopularScale,
        safe_only: bool,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, Error> {
        let base = if safe_only {
            "https://e926.net"
        } else {
            API_BASE
        };
        let request = self
            .http
            .get(format!("{base}/popular.json"))
            .query(&[("date", date), ("mode", "extended"), ("v2", "true")])
            .query(&[("scale", scale)]);
        let mut posts = self.post_list(if safe_only {
            request
        } else {
            with_auth(request, auth)
        })?;
        if safe_only {
            posts.retain(|post| post.rating == "s");
        }
        Ok(posts)
    }

    fn post_list(&self, request: RequestBuilder) -> Result<Vec<Post>, Error> {
        let response = self.send_checked(request)?;
        let body = response.bytes().map_err(map_reqwest_error)?;
        let raw: Vec<RawPost> = parse_json(body.as_ref())?;
        Ok(raw.into_iter().map(Post::from_raw).collect())
    }

    pub fn post(&self, id: u64, auth: Option<(&str, &str)>) -> Result<Post, Error> {
        let request = self
            .http
            .get(format!("{API_BASE}/posts/{id}.json"))
            .query(&[("mode", "extended"), ("v2", "true")]);
        let response = self.send_checked(with_auth(request, auth))?;
        let body = response.bytes().map_err(map_reqwest_error)?;
        let raw: RawPost = parse_json(body.as_ref())?;
        Ok(Post::from_raw(raw))
    }

    pub fn pool(&self, id: u64, auth: Option<(&str, &str)>) -> Result<Pool, Error> {
        let request = self.http.get(format!("{API_BASE}/pools/{id}.json"));
        let response = self.send_checked(with_auth(request, auth))?;
        parse_json(&response.bytes().map_err(map_reqwest_error)?)
    }

    /// Resolve public avatar previews for one page of authors in two batch requests.
    pub fn avatar_previews(
        &self,
        ids: &[u64],
        safe_only: bool,
    ) -> Result<std::collections::HashMap<u64, String>, Error> {
        use std::collections::HashMap;
        #[derive(Deserialize)]
        struct User {
            id: u64,
            avatar_id: Option<u64>,
        }
        if ids.is_empty() {
            return Ok(HashMap::new());
        }
        if ids.len() > 100 {
            return Err(Error::RequestRejected);
        }
        let user_ids = ids.iter().map(u64::to_string).collect::<Vec<_>>().join(",");
        let request = self
            .http
            .get(format!("{API_BASE}/users.json"))
            .query(&[("search[id]", user_ids.as_str()), ("limit", "100")]);
        let response = self
            .send_checked(request)?
            .bytes()
            .map_err(map_reqwest_error)?;
        let users: Vec<User> = parse_json(&response)?;
        let mut avatars: Vec<_> = users.iter().filter_map(|user| user.avatar_id).collect();
        if avatars.is_empty() {
            return Ok(HashMap::new());
        }
        avatars.sort_unstable();
        avatars.dedup();
        let mut tags = format!(
            "id:{}",
            avatars
                .iter()
                .map(u64::to_string)
                .collect::<Vec<_>>()
                .join(",")
        );
        if safe_only {
            tags.push_str(" rating:s");
        }
        let previews: HashMap<_, _> = self
            .search(&tags, 1, avatars.len() as u32, None)?
            .into_iter()
            .filter(|post| !post.preview.is_empty() && (!safe_only || post.rating == "s"))
            .map(|post| (post.id, post.preview))
            .collect();
        Ok(users
            .into_iter()
            .filter_map(|user| Some((user.id, previews.get(&user.avatar_id?)?.clone())))
            .collect())
    }

    /// List a single post's comments, newest first, with one-based paging.
    pub fn comments(
        &self,
        post_id: u64,
        page: u32,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Comment>, Error> {
        let request = self
            .http
            .get(format!("{API_BASE}/comments.json"))
            .query(&[("group_by", "comment")])
            .query(&[("search[post_id]", post_id)])
            .query(&[
                ("page", page.max(1)),
                ("limit", limit.clamp(1, MAX_SEARCH_LIMIT)),
            ]);
        let body = self
            .send_checked(with_auth(request, auth))?
            .bytes()
            .map_err(map_reqwest_error)?;
        parse_json(&body)
    }

    /// Submit once. A timeout can mean the server accepted the comment; don't automatically retry.
    pub fn create_comment(
        &self,
        post_id: u64,
        body: &str,
        auth: (&str, &str),
    ) -> Result<Comment, Error> {
        let body = body.trim();
        if body.is_empty() {
            return Err(Error::RequestRejected);
        }
        let request = self.http.post(format!("{API_BASE}/comments.json")).form(&[
            ("comment[post_id]", post_id.to_string().as_str()),
            ("comment[body]", body),
        ]);
        let response = self
            .send_checked(with_auth(request, Some(auth)))?
            .bytes()
            .map_err(map_reqwest_error)?;
        let comment: Comment = parse_json(&response)?;
        if comment.post_id != post_id || comment.id == 0 {
            return Err(Error::RequestRejected);
        }
        Ok(comment)
    }

    pub fn set_favorite(&self, id: u64, enabled: bool, auth: (&str, &str)) -> Result<(), Error> {
        let request = if enabled {
            self.http
                .post(format!("{API_BASE}/favorites.json"))
                .form(&[("post_id", id.to_string())])
        } else {
            self.http.delete(format!("{API_BASE}/favorites/{id}.json"))
        };
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        let body = response.bytes().map_err(map_reqwest_error)?;
        ensure_not_rejected(body.as_ref())
    }

    /// Look up public usage totals for a single batch of exact tag names.
    pub fn tag_counts(
        &self,
        names: &[String],
    ) -> Result<std::collections::HashMap<String, u64>, Error> {
        if names.is_empty() {
            return Ok(Default::default());
        }
        if names.len() > 100 {
            return Err(Error::RequestRejected);
        }
        let request = self
            .http
            .get(format!("{API_BASE}/tags.json"))
            .query(&[("search[name]", names.join(",").as_str()), ("limit", "100")]);
        let bytes = self
            .send_checked(request)?
            .bytes()
            .map_err(map_reqwest_error)?;
        let entries: Vec<TagEntry> = parse_json(&bytes)?;
        Ok(entries
            .into_iter()
            .filter_map(|entry| Some((entry.name?, entry.count?)))
            .collect())
    }

    pub fn suggestions(&self, prefix: &str) -> Result<Vec<String>, Error> {
        let pattern = if prefix.contains('*') {
            prefix.to_string()
        } else {
            format!("{prefix}*")
        };
        let limit_s = SUGGESTION_LIMIT.to_string();
        let query = [
            ("search[name_matches]", pattern.as_str()),
            ("search[order]", "count"),
            ("limit", limit_s.as_str()),
        ];

        let request = self.http.get(format!("{API_BASE}/tags.json")).query(&query);
        let response = self.send_checked(request)?;
        let body = response.bytes().map_err(map_reqwest_error)?;
        parse_suggestions(body.as_ref())
    }

    pub fn account_avatar(
        &self,
        auth: (&str, &str),
        safe_only: bool,
    ) -> Result<Option<String>, Error> {
        #[derive(Deserialize)]
        struct Profile {
            avatar_id: Option<u64>,
        }
        let request = self.http.get(format!("{API_BASE}/users/me.json"));
        let bytes = self
            .send_checked(with_auth(request, Some(auth)))?
            .bytes()
            .map_err(map_reqwest_error)?;
        let profile: Profile = parse_json(&bytes)?;
        let Some(id) = profile.avatar_id else {
            return Ok(None);
        };
        let post = self.post(id, Some(auth))?;
        Ok(
            (!post.preview.is_empty() && (!safe_only || post.rating == "s"))
                .then_some(post.preview),
        )
    }

    /// Fetch the authenticated account's app-visible settings.
    pub fn settings(&self, auth: (&str, &str)) -> Result<AccountSettings, Error> {
        let request = self.http.get(format!("{API_BASE}/users/me.json"));
        let bytes = self
            .send_checked(with_auth(request, Some(auth)))?
            .bytes()
            .map_err(map_reqwest_error)?;
        parse_account_settings(bytes.as_ref())
    }

    /// Update changed whitelisted preferences, then refetch from the server.
    pub fn update_settings(
        &self,
        id: u64,
        changes: &serde_json::Value,
        auth: (&str, &str),
    ) -> Result<AccountSettings, Error> {
        let form = patch_form(changes)?;
        if !form.is_empty() {
            let request = self
                .http
                .patch(format!("{API_BASE}/users/{id}.json"))
                .form(&form);
            let body = self
                .send_checked(with_auth(request, Some(auth)))?
                .bytes()
                .map_err(map_reqwest_error)?;
            ensure_not_rejected(body.as_ref())?;
        }
        let settings = self.settings(auth)?;
        if settings.id != id {
            return Err(Error::RequestRejected);
        }
        Ok(settings)
    }

    pub fn verify(&self, auth: (&str, &str)) -> Result<(), Error> {
        let request = self.http.get(format!("{API_BASE}/users/me.json"));
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        let body = response.bytes().map_err(map_reqwest_error)?;
        check_identity(body.as_ref())
    }

    fn send_checked(&self, request: RequestBuilder) -> Result<Response, Error> {
        self.limiter.acquire();
        let response = request.send().map_err(map_reqwest_error)?;
        let status = response.status();
        if !status.is_success() {
            return Err(Error::Status {
                status: status.as_u16(),
            });
        }
        Ok(response)
    }
}

fn with_auth(request: RequestBuilder, auth: Option<(&str, &str)>) -> RequestBuilder {
    match auth {
        Some((username, api_key)) => request.basic_auth(username, Some(api_key)),
        None => request,
    }
}

fn map_reqwest_error(error: reqwest::Error) -> Error {
    let kind = if error.is_timeout() {
        "timeout"
    } else if error.is_connect() {
        "connection failed"
    } else if error.is_redirect() {
        "redirect blocked"
    } else if error.is_body() {
        "request body failed"
    } else if error.is_decode() {
        "response decode failed"
    } else {
        "request failed"
    };
    Error::Http { kind }
}

fn map_json_error(error: serde_json::Error) -> Error {
    use serde_json::error::Category;
    let kind = match error.classify() {
        Category::Io => "I/O error",
        Category::Syntax => "syntax error",
        Category::Data => "unexpected data shape",
        Category::Eof => "unexpected end of response",
    };
    Error::Json { kind }
}

pub(crate) fn parse_json<T: DeserializeOwned>(bytes: &[u8]) -> Result<T, Error> {
    serde_json::from_slice(bytes).map_err(map_json_error)
}

pub(crate) fn parse_suggestions(body: &[u8]) -> Result<Vec<String>, Error> {
    let parsed: SuggestionsResponse = parse_json(body)?;
    let mut entries = match parsed {
        SuggestionsResponse::List(entries) => entries,
        SuggestionsResponse::Wrapped { tags } => tags,
    };
    entries.sort_by(|a, b| b.count.unwrap_or(0).cmp(&a.count.unwrap_or(0)));
    Ok(entries
        .into_iter()
        .filter_map(|entry| entry.name)
        .filter(|name| !name.is_empty())
        .collect())
}

pub(crate) fn check_identity(body: &[u8]) -> Result<(), Error> {
    let me: IdentityResponse = parse_json(body)?;
    let is_anonymous = me.id.is_none()
        || me
            .name
            .as_deref()
            .map_or(false, |name| name.eq_ignore_ascii_case("anonymous"));
    if is_anonymous {
        Err(Error::AuthenticationFailed)
    } else {
        Ok(())
    }
}

pub(crate) fn ensure_not_rejected(body: &[u8]) -> Result<(), Error> {
    if body.iter().all(|byte| byte.is_ascii_whitespace()) {
        return Ok(());
    }
    let value: serde_json::Value = parse_json(body)?;
    if value.get("success").and_then(|v| v.as_bool()) == Some(false) {
        return Err(Error::RequestRejected);
    }
    Ok(())
}

#[derive(Deserialize)]
#[serde(untagged)]
enum SuggestionsResponse {
    List(Vec<TagEntry>),
    Wrapped { tags: Vec<TagEntry> },
}

#[derive(Deserialize)]
struct TagEntry {
    #[serde(default)]
    name: Option<String>,
    #[serde(default, alias = "post_count")]
    count: Option<u64>,
}

#[derive(Deserialize)]
struct IdentityResponse {
    #[serde(default)]
    id: Option<u64>,
    #[serde(default)]
    name: Option<String>,
}
