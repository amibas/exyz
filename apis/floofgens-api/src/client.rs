use crate::limiter::DefaultLimiter;
use crate::model::{
    parse_account_settings, patch_form, AccountSettings, Comment, CommentVoteResult, Identity,
    Note, Pool, PoolQuery, PopularScale, Post, PostPage, Tag, TagCategory, TagOrder, TagQuery,
    User, VoteResult,
};
use crate::{AsyncError, AsyncRateLimiter, Auth};
use reqwest::header::{HeaderValue, RETRY_AFTER};
use reqwest::{Client as Http, RequestBuilder, Response, Url};
use serde::de::DeserializeOwned;
use serde::Deserialize;
use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, SystemTime};

const SITE: &str = "https://floofgens.net";
pub(crate) const MAX_SEARCH_LIMIT: u32 = 320;

/// HTTP configuration for a Floofgens API client.
#[derive(Clone)]
pub struct ClientConfig {
    pub base_url: String,
    /// Overrides the default per-client limiter when provided.
    pub limiter: Option<Arc<dyn AsyncRateLimiter>>,
}

impl ClientConfig {
    /// Configure a Floofgens-compatible URL, including an optional path prefix.
    pub fn new(base_url: impl Into<String>) -> Self {
        Self {
            base_url: base_url.into(),
            limiter: None,
        }
    }
}

impl Default for ClientConfig {
    fn default() -> Self {
        Self::new(SITE)
    }
}

fn validate_base_url(value: &str, allow_loopback: bool) -> Result<Url, AsyncError> {
    let (_, rest) = value.split_once("://").ok_or(AsyncError::Invalid)?;
    let authority = rest.split(['/', '?', '#']).next().unwrap_or_default();
    if authority.is_empty()
        || authority.contains('@')
        || value.contains('\\')
        || value
            .bytes()
            .any(|byte| byte.is_ascii_control() || byte == b' ')
    {
        return Err(AsyncError::Invalid);
    }
    let url = Url::parse(value).map_err(|_| AsyncError::Invalid)?;
    let loopback = allow_loopback
        && url.scheme() == "http"
        && authority.split(':').next() == Some("127.0.0.1");
    if (url.scheme() != "https" && !loopback)
        || url.host().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return Err(AsyncError::Invalid);
    }
    Ok(url)
}

fn network(error: reqwest::Error) -> AsyncError {
    AsyncError::Network(error.without_url())
}

fn retry_after(response: &Response) -> Option<Duration> {
    if !matches!(
        response.status(),
        reqwest::StatusCode::TOO_MANY_REQUESTS | reqwest::StatusCode::SERVICE_UNAVAILABLE
    ) {
        return None;
    }
    let value = response.headers().get(RETRY_AFTER)?.to_str().ok()?.trim();
    let delay = if value.bytes().all(|byte| byte.is_ascii_digit()) {
        Duration::from_secs(value.parse::<u64>().ok()?)
    } else {
        let date = httpdate::parse_http_date(value).ok()?;
        date.duration_since(SystemTime::now()).unwrap_or_default()
    };
    Some(delay)
}

/// Native async Floofgens API client. Clones share HTTP connections and rate limiting.
#[derive(Clone)]
pub struct AsyncClient {
    pub(crate) http: Http,
    pub(crate) base_url: Arc<str>,
    pub(crate) origin_len: usize,
    pub(crate) limiter: Arc<dyn AsyncRateLimiter>,
}

impl AsyncClient {
    pub fn new(user_agent: &str) -> Result<Self, AsyncError> {
        Self::with_config(user_agent, ClientConfig::default())
    }

    pub fn with_base_url(user_agent: &str, base_url: &str) -> Result<Self, AsyncError> {
        Self::with_config(user_agent, ClientConfig::new(base_url))
    }

    pub fn with_config(user_agent: &str, config: ClientConfig) -> Result<Self, AsyncError> {
        Self::with_config_inner(user_agent, config, false)
    }

    #[cfg(feature = "test-loopback")]
    #[doc(hidden)]
    pub fn with_test_base_url(user_agent: &str, base_url: &str) -> Result<Self, AsyncError> {
        Self::with_test_config(user_agent, ClientConfig::new(base_url))
    }

    #[cfg(feature = "test-loopback")]
    #[doc(hidden)]
    pub fn with_test_config(user_agent: &str, config: ClientConfig) -> Result<Self, AsyncError> {
        Self::with_config_inner(user_agent, config, true)
    }

    fn with_config_inner(
        user_agent: &str,
        config: ClientConfig,
        allow_loopback: bool,
    ) -> Result<Self, AsyncError> {
        let user_agent = user_agent.trim();
        if user_agent.is_empty() {
            return Err(AsyncError::Invalid);
        }
        let header_value =
            HeaderValue::from_bytes(user_agent.as_bytes()).map_err(|_| AsyncError::Invalid)?;
        let base_url = validate_base_url(&config.base_url, allow_loopback)?;
        let http = Http::builder()
            .user_agent(header_value)
            .https_only(base_url.scheme() == "https")
            .redirect(reqwest::redirect::Policy::none())
            .retry(reqwest::retry::never())
            .timeout(Duration::from_secs(30))
            .connect_timeout(Duration::from_secs(10))
            .build()
            .map_err(network)?;
        let origin_len = base_url.as_str().len() - base_url.path().len();
        Ok(Self {
            http,
            base_url: Arc::from(base_url.as_str().trim_end_matches('/')),
            origin_len,
            limiter: config
                .limiter
                .unwrap_or_else(|| Arc::new(DefaultLimiter::new())),
        })
    }

    /// Replace the rate limiter for this client.
    pub fn with_rate_limiter(mut self, limiter: Arc<dyn AsyncRateLimiter>) -> Self {
        self.limiter = limiter;
        self
    }

    async fn send(
        &self,
        mut req: RequestBuilder,
        auth: Option<Auth<'_>>,
    ) -> Result<Response, AsyncError> {
        if let Some(auth) = auth {
            if auth.username.trim().is_empty() || auth.api_key.trim().is_empty() {
                return Err(AsyncError::Invalid);
            }
            req = req.basic_auth(auth.username, Some(auth.api_key));
        }
        let request = req.build().map_err(network)?;
        let origin = &self.base_url[..self.origin_len];
        self.limiter.acquire(origin).await;
        let response = self.http.execute(request).await.map_err(network)?;
        let status = response.status();
        if status.is_success() {
            return Ok(response);
        }
        if let Some(delay) = retry_after(&response) {
            self.limiter.on_retry_after(origin, delay);
            return Err(AsyncError::RateLimited {
                status: status.as_u16(),
                retry_after: delay,
            });
        }
        Err(AsyncError::Status(status.as_u16()))
    }

    async fn json<T: DeserializeOwned>(
        &self,
        req: RequestBuilder,
        auth: Option<Auth<'_>>,
    ) -> Result<T, AsyncError> {
        Ok(serde_json::from_slice(
            &self.send(req, auth).await?.bytes().await.map_err(network)?,
        )?)
    }

    async fn list<T: DeserializeOwned>(
        &self,
        req: RequestBuilder,
        auth: Option<Auth<'_>>,
        envelopes: &[&str],
    ) -> Result<Vec<T>, AsyncError> {
        let value: serde_json::Value = self.json(req, auth).await?;
        let list = match value {
            serde_json::Value::Array(_) => value,
            serde_json::Value::Object(mut object) => envelopes
                .iter()
                .find_map(|key| object.remove(*key))
                .unwrap_or(serde_json::Value::Null),
            _ => serde_json::Value::Null,
        };
        Ok(serde_json::from_value(list)?)
    }

    fn page_param(page: PostPage) -> Result<Option<String>, AsyncError> {
        Ok(match page {
            PostPage::First => None,
            PostPage::Number(number) => Some(number.max(1).to_string()),
            PostPage::Before(0) | PostPage::After(0) => return Err(AsyncError::Invalid),
            PostPage::Before(id) => Some(format!("b{id}")),
            PostPage::After(id) => Some(format!("a{id}")),
        })
    }

    fn add_page(
        mut params: Vec<(&'static str, String)>,
        page: PostPage,
    ) -> Result<Vec<(&'static str, String)>, AsyncError> {
        if let Some(value) = Self::page_param(page)? {
            params.push(("page", value));
        }
        Ok(params)
    }

    pub async fn search(
        &self,
        tags: &str,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, AsyncError> {
        self.search_page(tags, PostPage::Number(page), limit, auth)
            .await
    }

    /// Search posts using a numbered page or a Floofgens post ID cursor (`?mode=extended`).
    pub async fn search_page(
        &self,
        tags: &str,
        page: PostPage,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, AsyncError> {
        let mut params: Vec<(&'static str, String)> = vec![
            ("tags", tags.to_owned()),
            ("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()),
            ("mode", "extended".to_owned()),
        ];
        params = Self::add_page(params, page)?;
        let req = self
            .http
            .get(format!("{}/posts.json", self.base_url))
            .query(&params);
        self.list(req, auth, &["posts"]).await
    }

    /// The site's calendar leaderboard (`GET /popular.json?mode=extended`).
    /// Pass `safe_mode = true` so Floofgens applies server-side safe filtering.
    pub async fn popular(
        &self,
        date: &str,
        scale: PopularScale,
        safe_mode: bool,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, AsyncError> {
        if date.trim().is_empty() {
            return Err(AsyncError::Invalid);
        }
        let mut params: Vec<(&'static str, String)> = vec![
            ("date", date.to_owned()),
            ("scale", scale.as_str().to_owned()),
            ("mode", "extended".to_owned()),
        ];
        if safe_mode {
            params.push(("safe_mode", "true".to_owned()));
        }
        let req = self
            .http
            .get(format!("{}/popular.json", self.base_url))
            .query(&params);
        self.list(req, auth, &["posts"]).await
    }

    /// List pools (series and collections) with Floofgens search filters.
    pub async fn pools(
        &self,
        query: &PoolQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Pool>, AsyncError> {
        let params = pool_query_params(query)?;
        let req = self
            .http
            .get(format!("{}/pools.json", self.base_url))
            .query(&params);
        self.list(req, auth, &["pools"]).await
    }

    /// Fetch one pool by ID.
    pub async fn pool(&self, id: u64, auth: Option<Auth<'_>>) -> Result<Pool, AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self.http.get(format!("{}/pools/{id}.json", self.base_url));
        let value: serde_json::Value = self.json(req, auth).await?;
        Ok(serde_json::from_value(unwrap_envelope(value, "pool"))?)
    }

    /// Fetch a public user profile by numeric Site user ID.
    pub async fn user(&self, id: u64, auth: Option<Auth<'_>>) -> Result<User, AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self.http.get(format!("{}/users/{id}.json", self.base_url));
        self.json(req, auth).await
    }

    /// Fetch active notes anchored to one post.
    pub async fn notes(
        &self,
        post_id: u64,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Note>, AsyncError> {
        if post_id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .get(format!("{}/notes.json", self.base_url))
            .query(&[
                ("search[post_id]", post_id.to_string()),
                ("search[is_active]", "true".to_owned()),
                ("limit", "320".to_owned()),
            ]);
        self.list(req, auth, &["notes"]).await
    }

    /// List an owner's favorites, or the authenticated viewer's when owner is absent.
    pub async fn favorites(
        &self,
        user_id: Option<u64>,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, AsyncError> {
        if user_id == Some(0) || (user_id.is_none() && auth.is_none()) {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .get(format!("{}/favorites.json", self.base_url))
            .query(&[
                ("page", page.max(1).to_string()),
                ("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()),
                ("mode", "extended".to_owned()),
            ]);
        let req = match user_id {
            Some(id) => req.query(&[("user_id", id)]),
            None => req,
        };
        self.list(req, auth, &["posts", "favorites"]).await
    }

    pub async fn vote(
        &self,
        post_id: u64,
        score: i8,
        no_unvote: bool,
        auth: Auth<'_>,
    ) -> Result<VoteResult, AsyncError> {
        if post_id == 0 || !matches!(score, -1 | 1) {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .post(format!("{}/posts/{post_id}/votes.json", self.base_url))
            .query(&[
                ("score", score.to_string()),
                ("no_unvote", no_unvote.to_string()),
            ]);
        self.json(req, Some(auth)).await
    }

    pub async fn delete_vote(&self, post_id: u64, auth: Auth<'_>) -> Result<(), AsyncError> {
        if post_id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .delete(format!("{}/posts/{post_id}/votes.json", self.base_url));
        let body = self
            .send(req, Some(auth))
            .await?
            .bytes()
            .await
            .map_err(network)?;
        ensure_not_rejected(&body)
    }

    /// Add or remove a favorite (`POST /favorites.json` / `DELETE /favorites/{id}.json`).
    pub async fn set_favorite(
        &self,
        id: u64,
        enabled: bool,
        auth: Auth<'_>,
    ) -> Result<(), AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = if enabled {
            self.http
                .post(format!("{}/favorites.json", self.base_url))
                .form(&[("post_id", id.to_string())])
        } else {
            self.http
                .delete(format!("{}/favorites/{id}.json", self.base_url))
        };
        let body = self
            .send(req, Some(auth))
            .await?
            .bytes()
            .await
            .map_err(network)?;
        ensure_not_rejected(&body)
    }

    /// Verify the authenticated account through `/users/me.json`.
    /// Anonymous or zero-ID responses are rejected as authentication failures.
    pub async fn verify(&self, auth: Auth<'_>) -> Result<Identity, AsyncError> {
        let AccountSettings { id, name, .. } = self.settings(auth).await?;
        Ok(Identity { id, name })
    }

    /// Fetch the authenticated account's app-visible settings from `/users/me.json`.
    pub async fn settings(&self, auth: Auth<'_>) -> Result<AccountSettings, AsyncError> {
        let req = self.http.get(format!("{}/users/me.json", self.base_url));
        let bytes = self
            .send(req, Some(auth))
            .await?
            .bytes()
            .await
            .map_err(network)?;
        parse_account_settings(&bytes)
    }

    /// Update changed whitelisted preferences (`PATCH /users/{id}.json`), then refetch settings.
    pub async fn update_settings(
        &self,
        id: u64,
        changes: &serde_json::Value,
        auth: Auth<'_>,
    ) -> Result<AccountSettings, AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        // Validate auth credentials up front even when there is nothing to PATCH.
        if auth.username.trim().is_empty() || auth.api_key.trim().is_empty() {
            return Err(AsyncError::Invalid);
        }
        let form = patch_form(changes)?;
        if !form.is_empty() {
            let req = self
                .http
                .patch(format!("{}/users/{id}.json", self.base_url))
                .form(&form);
            let body = self
                .send(req, Some(auth))
                .await?
                .bytes()
                .await
                .map_err(network)?;
            ensure_not_rejected(&body)?;
        }
        let settings = self.settings(auth).await?;
        if settings.id != id {
            return Err(AsyncError::Rejected);
        }
        Ok(settings)
    }

    /// List structured comments for one post via `/comments.json?group_by=comment`.
    /// Avoids `/posts/:id/comments.json`, which returns HTML wrapped in JSON.
    pub async fn comments(
        &self,
        post_id: u64,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Comment>, AsyncError> {
        if post_id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .get(format!("{}/comments.json", self.base_url))
            .query(&[
                ("group_by", "comment".to_owned()),
                ("search[post_id]", post_id.to_string()),
                ("page", page.max(1).to_string()),
                ("limit", limit.clamp(1, 100).to_string()),
            ]);
        self.list(req, auth, &["comments"]).await
    }

    pub async fn comment(&self, id: u64, auth: Option<Auth<'_>>) -> Result<Comment, AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .get(format!("{}/comments/{id}.json", self.base_url));
        let value = self.json(req, auth).await?;
        parse_comment_value(value)
    }

    pub async fn hide_comment(&self, id: u64, auth: Auth<'_>) -> Result<Comment, AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .post(format!("{}/comments/{id}/hide.json", self.base_url));
        let value = self.json(req, Some(auth)).await?;
        parse_comment_value(value)
    }

    pub async fn vote_comment(
        &self,
        id: u64,
        score: i8,
        no_unvote: bool,
        auth: Auth<'_>,
    ) -> Result<CommentVoteResult, AsyncError> {
        if id == 0 || !matches!(score, -1 | 1) {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .post(format!("{}/comments/{id}/votes.json", self.base_url))
            .query(&[
                ("score", score.to_string()),
                ("no_unvote", no_unvote.to_string()),
            ]);
        self.json(req, Some(auth)).await
    }

    pub async fn delete_comment_vote(&self, id: u64, auth: Auth<'_>) -> Result<(), AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .delete(format!("{}/comments/{id}/votes.json", self.base_url));
        let body = self
            .send(req, Some(auth))
            .await?
            .bytes()
            .await
            .map_err(network)?;
        ensure_not_rejected(&body)
    }

    pub async fn update_comment(
        &self,
        id: u64,
        body: &str,
        auth: Auth<'_>,
    ) -> Result<(), AsyncError> {
        if id == 0 || body.trim().is_empty() {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .patch(format!("{}/comments/{id}.json", self.base_url))
            .form(&[("comment[body]", body.trim())]);
        let bytes = self
            .send(req, Some(auth))
            .await?
            .bytes()
            .await
            .map_err(network)?;
        ensure_not_rejected(&bytes)
    }

    /// Create a comment on a post (`POST /comments.json`).
    pub async fn create_comment(
        &self,
        post_id: u64,
        body: &str,
        auth: Auth<'_>,
    ) -> Result<Comment, AsyncError> {
        if post_id == 0 || body.trim().is_empty() {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .post(format!("{}/comments.json", self.base_url))
            .form(&[
                ("comment[post_id]", post_id.to_string()),
                ("comment[body]", body.trim().to_owned()),
            ]);
        let bytes = self
            .send(req, Some(auth))
            .await?
            .bytes()
            .await
            .map_err(network)?;
        let value: serde_json::Value = serde_json::from_slice(&bytes)?;
        let comment = parse_comment_value(value)?;
        if comment.post_id != post_id || comment.id == 0 {
            return Err(AsyncError::Rejected);
        }
        Ok(comment)
    }

    /// Query `/tags.json` (tag and artist suggestions, exact-name lookups).
    pub async fn tags(
        &self,
        query: &TagQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Tag>, AsyncError> {
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(name) = &query.name {
            if !name.trim().is_empty() {
                params.push(("search[name]", name.clone()));
            }
        }
        if let Some(name) = &query.name_matches {
            if !name.trim().is_empty() {
                params.push(("search[name_matches]", name.clone()));
            }
        }
        if let Some(category) = query.category {
            params.push(("search[category]", category.value().to_string()));
        }
        if let Some(order) = query.order {
            params.push(("search[order]", order.as_str().to_owned()));
        }
        if let Some(hide_empty) = query.hide_empty {
            params.push(("search[hide_empty]", hide_empty.to_string()));
        }
        if let Some(limit) = query.limit {
            params.push(("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()));
        }
        params = Self::add_page(params, query.page)?;
        let req = self
            .http
            .get(format!("{}/tags.json", self.base_url))
            .query(&params);
        self.list(req, auth, &["tags"]).await
    }

    /// Tag suggestions through `/tags.json` (works for short prefixes; caps at 20 items).
    pub async fn suggestions(
        &self,
        prefix: &str,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Tag>, AsyncError> {
        self.suggest(prefix, limit, auth, None).await
    }

    /// Artist suggestions through `/tags.json` with `search[category]=1`.
    pub async fn artist_suggestions(
        &self,
        prefix: &str,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Tag>, AsyncError> {
        self.suggest(prefix, limit, auth, Some(TagCategory::Artist))
            .await
    }

    async fn suggest(
        &self,
        prefix: &str,
        limit: u32,
        auth: Option<Auth<'_>>,
        category: Option<TagCategory>,
    ) -> Result<Vec<Tag>, AsyncError> {
        let query = TagQuery {
            name_matches: Some(format!("{prefix}*")),
            category,
            order: Some(TagOrder::Count),
            hide_empty: Some(true),
            limit: Some(limit.clamp(1, 20)),
            ..Default::default()
        };
        self.tags(&query, auth).await
    }

    /// Look up public post totals for one batch of exact tag names.
    pub async fn tag_counts(&self, names: &[String]) -> Result<HashMap<String, u64>, AsyncError> {
        if names.is_empty() {
            return Ok(HashMap::new());
        }
        if names.len() > 100 {
            return Err(AsyncError::Invalid);
        }
        let query = names.join(",");
        let req = self
            .http
            .get(format!("{}/tags.json", self.base_url))
            .query(&[("search[name]", query.as_str()), ("limit", "100")]);
        let entries: Vec<TagCountEntry> = self.list(req, None, &["tags"]).await?;
        Ok(entries
            .into_iter()
            .filter_map(|entry| {
                let name = entry.name?;
                let count = entry.post_count?;
                (count >= 0).then_some((name, count as u64))
            })
            .collect())
    }

    /// Fetch one post in Glutamate v2 extended mode.
    pub async fn post(&self, id: u64, auth: Option<Auth<'_>>) -> Result<Post, AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .get(format!("{}/posts/{id}.json", self.base_url))
            .query(&[("mode", "extended")]);
        let value: serde_json::Value = self.json(req, auth).await?;
        Ok(serde_json::from_value(unwrap_envelope(value, "post"))?)
    }
}

fn ensure_not_rejected(body: &[u8]) -> Result<(), AsyncError> {
    if body.is_empty() {
        return Ok(());
    }
    let value: serde_json::Value = serde_json::from_slice(body)?;
    if value.get("success").and_then(serde_json::Value::as_bool) == Some(false) {
        return Err(AsyncError::Rejected);
    }
    Ok(())
}

fn unwrap_envelope(mut value: serde_json::Value, field: &str) -> serde_json::Value {
    if let serde_json::Value::Object(object) = &mut value {
        if let Some(inner) = object.remove(field) {
            if !inner.is_null() {
                return inner;
            }
        }
    }
    value
}

fn parse_comment_value(value: serde_json::Value) -> Result<Comment, AsyncError> {
    if value.get("success").and_then(serde_json::Value::as_bool) == Some(false) {
        return Err(AsyncError::Rejected);
    }
    Ok(serde_json::from_value(unwrap_envelope(value, "comment"))?)
}

#[derive(Deserialize)]
struct TagCountEntry {
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    post_count: Option<i64>,
}

fn pool_query_params(query: &PoolQuery) -> Result<Vec<(&'static str, String)>, AsyncError> {
    let mut params: Vec<(&'static str, String)> = Vec::new();
    if let Some(value) = &query.name_matches {
        if !value.trim().is_empty() {
            params.push(("search[name_matches]", value.clone()));
        }
    }
    if let Some(ids) = &query.ids {
        if ids.is_empty() || ids.contains(&0) {
            return Err(AsyncError::Invalid);
        }
        let ids = ids.iter().map(u64::to_string).collect::<Vec<_>>().join(",");
        params.push(("search[id]", ids));
    }
    if let Some(value) = &query.description_matches {
        if !value.trim().is_empty() {
            params.push(("search[description_matches]", value.clone()));
        }
    }
    if let Some(value) = &query.creator_name {
        if !value.trim().is_empty() {
            params.push(("search[creator_name]", value.clone()));
        }
    }
    if let Some(creator_id) = query.creator_id {
        if creator_id == 0 {
            return Err(AsyncError::Invalid);
        }
        params.push(("search[creator_id]", creator_id.to_string()));
    }
    if let Some(is_active) = query.is_active {
        params.push(("search[is_active]", is_active.to_string()));
    }
    if let Some(category) = query.category {
        params.push(("search[category]", category.as_str().to_owned()));
    }
    if let Some(order) = query.order {
        params.push(("search[order]", order.as_str().to_owned()));
    }
    if let Some(limit) = query.limit {
        params.push(("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()));
    }
    params = AsyncClient::add_page(params, query.page)?;
    Ok(params)
}
