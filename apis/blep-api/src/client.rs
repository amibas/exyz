use crate::limiter::DefaultLimiter;
use crate::model::{
    parse_account_settings, patch_form, AccountSettings, Comment, CommentVoteResult, Identity,
    Note, NoteEdit, NoteQuery, Pool, PoolDraft, PoolQuery, PoolUpdate, PopularScale, Post,
    PostFlag, PostFlagDraft, PostFlagQuery, PostPage, PostUpdate, Posts, Single, Tag, TagOrder,
    TagQuery, TagRelation, TagRelationQuery, UploadDraft, UploadResult, User, VoteResult,
};
use crate::{AsyncError, AsyncRateLimiter, Auth};
use reqwest::header::RETRY_AFTER;
use reqwest::multipart::Form;
use reqwest::{Client as Http, RequestBuilder, Response, StatusCode, Url};
use serde::de::DeserializeOwned;
use serde::Deserialize;
use std::collections::HashMap;
use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, SystemTime};

const SITE: &str = "https://blep.art";

/// HTTP configuration for a Blep API client.
#[derive(Clone)]
pub struct ClientConfig {
    pub base_url: String,
    /// Overrides the default per-client limiter when provided.
    pub limiter: Option<Arc<dyn AsyncRateLimiter>>,
}

impl ClientConfig {
    /// Configure a Blep-compatible URL, including an optional path prefix.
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
    let loopback = (cfg!(test) || allow_loopback)
        && url.scheme() == "http"
        && authority.split(':').next() == Some("127.0.0.1");
    if (url.scheme() != "https" && !loopback)
        || url.host().is_none()
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return Err(AsyncError::Invalid);
    }
    Ok(url)
}

fn network(e: reqwest::Error) -> AsyncError {
    AsyncError::Network(e.without_url())
}

fn retry_after(response: &Response) -> Option<Duration> {
    if !matches!(
        response.status(),
        StatusCode::TOO_MANY_REQUESTS | StatusCode::SERVICE_UNAVAILABLE
    ) {
        return None;
    }
    let value = response.headers().get(RETRY_AFTER)?.to_str().ok()?.trim();
    if value.bytes().all(|byte| byte.is_ascii_digit()) {
        return value.parse().ok().map(Duration::from_secs);
    }
    let date = httpdate::parse_http_date(value).ok()?;
    Some(date.duration_since(SystemTime::now()).unwrap_or_default())
}

/// Native async Blep API client. Clones share HTTP connections and rate limiting.
#[derive(Clone)]
pub struct AsyncClient {
    http: Http,
    base_url: Arc<str>,
    origin_len: usize,
    limiter: Arc<dyn AsyncRateLimiter>,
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
        Self::with_config_inner(user_agent, ClientConfig::new(base_url), true)
    }

    fn with_config_inner(
        user_agent: &str,
        config: ClientConfig,
        allow_loopback: bool,
    ) -> Result<Self, AsyncError> {
        if user_agent.trim().is_empty() {
            return Err(AsyncError::Invalid);
        }
        let base_url = validate_base_url(&config.base_url, allow_loopback)?;
        let http = Http::builder()
            .user_agent(user_agent)
            .https_only(base_url.scheme() == "https")
            .redirect(reqwest::redirect::Policy::none())
            .retry(reqwest::retry::never())
            .timeout(Duration::from_secs(30))
            .connect_timeout(Duration::from_secs(10))
            .build()
            .map_err(network)?;
        // The validated URL has no query or fragment after its path.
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

    async fn send_allowing_status(
        &self,
        mut req: RequestBuilder,
        auth: Option<Auth<'_>>,
        allowed_status: Option<StatusCode>,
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
        if status.is_success() || Some(status) == allowed_status {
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

    async fn send(
        &self,
        req: RequestBuilder,
        auth: Option<Auth<'_>>,
    ) -> Result<Response, AsyncError> {
        self.send_allowing_status(req, auth, None).await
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
        envelope: &str,
    ) -> Result<Vec<T>, AsyncError> {
        let value: serde_json::Value = self.json(req, auth).await?;
        let list = match value {
            serde_json::Value::Array(_) => value,
            serde_json::Value::Object(mut object) => {
                object.remove(envelope).unwrap_or(serde_json::Value::Null)
            }
            _ => serde_json::Value::Null,
        };
        Ok(serde_json::from_value(list)?)
    }

    async fn expect_ok(
        &self,
        req: RequestBuilder,
        auth: Option<Auth<'_>>,
    ) -> Result<(), AsyncError> {
        let body = self.send(req, auth).await?.bytes().await.map_err(network)?;
        ensure_not_rejected(&body)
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

    fn validate_note_edit(edit: &NoteEdit) -> Result<(), AsyncError> {
        if edit.width == 0 || edit.height == 0 || edit.body.trim().is_empty() {
            return Err(AsyncError::Invalid);
        }
        Ok(())
    }

    fn rating_param(value: &str) -> Result<String, AsyncError> {
        let rating = value.trim().to_ascii_lowercase();
        if matches!(rating.as_str(), "s" | "q" | "e") {
            Ok(rating)
        } else {
            Err(AsyncError::Invalid)
        }
    }

    fn upload_fields(draft: &UploadDraft) -> Result<Vec<(&'static str, String)>, AsyncError> {
        if draft.tags.trim().is_empty() || draft.parent_id == Some(0) {
            return Err(AsyncError::Invalid);
        }
        let rating = Self::rating_param(&draft.rating)?;
        let mut fields = vec![
            ("upload[tag_string]", draft.tags.trim().to_string()),
            ("upload[source]", draft.source.clone()),
            ("upload[rating]", rating),
        ];
        if let Some(description) = &draft.description {
            fields.push(("upload[description]", description.clone()));
        }
        if let Some(parent_id) = draft.parent_id {
            fields.push(("upload[parent_id]", parent_id.to_string()));
        }
        if let Some(referer_url) = &draft.referer_url {
            fields.push(("upload[referer_url]", referer_url.clone()));
        }
        if let Some(md5) = &draft.md5_confirmation {
            fields.push(("upload[md5_confirmation]", md5.clone()));
        }
        if let Some(as_pending) = draft.as_pending {
            fields.push(("upload[as_pending]", as_pending.to_string()));
        }
        Ok(fields)
    }

    async fn upload_result(
        &self,
        req: RequestBuilder,
        auth: Auth<'_>,
    ) -> Result<UploadResult, AsyncError> {
        let response = self
            .send_allowing_status(req, Some(auth), Some(StatusCode::PRECONDITION_FAILED))
            .await?;
        let status = response.status();
        let body = response.bytes().await.map_err(network)?;
        if body.is_empty() {
            return Err(AsyncError::Status(status.as_u16()));
        }
        let result: UploadResult = serde_json::from_slice(&body)?;
        if status.is_success() && result.success {
            return Ok(result);
        }
        Err(AsyncError::UploadRejected {
            reason: result
                .reason
                .unwrap_or_else(|| format!("Blep returned HTTP {}", status.as_u16())),
            location: result.location,
            post_id: result.post_id,
        })
    }

    fn note_form(edit: &NoteEdit) -> Vec<(&'static str, String)> {
        vec![
            ("note[x]", edit.x.to_string()),
            ("note[y]", edit.y.to_string()),
            ("note[width]", edit.width.to_string()),
            ("note[height]", edit.height.to_string()),
            ("note[body]", edit.body.trim().to_string()),
        ]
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

    /// Search posts using a numbered page or a Blep post ID cursor.
    pub async fn search_page(
        &self,
        tags: &str,
        page: PostPage,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, AsyncError> {
        let req = self
            .http
            .get(format!("{}/posts.json", self.base_url))
            .query(&[("tags", tags)])
            .query(&[("limit", limit.clamp(1, 320))]);
        let req = match Self::page_param(page)? {
            Some(page) => req.query(&[("page", page)]),
            None => req,
        };
        Ok(self.json::<Posts>(req, auth).await?.posts)
    }

    pub async fn post(&self, id: u64, auth: Option<Auth<'_>>) -> Result<Post, AsyncError> {
        Ok(self
            .json::<Single>(
                self.http.get(format!("{}/posts/{id}.json", self.base_url)),
                auth,
            )
            .await?
            .post)
    }

    pub async fn popular(
        &self,
        date: &str,
        scale: PopularScale,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, AsyncError> {
        let req = self
            .http
            .get(format!("{}/popular.json", self.base_url))
            .query(&[("date", date)])
            .query(&[("scale", scale)]);
        Ok(self.json::<Posts>(req, auth).await?.posts)
    }

    pub async fn suggestions(&self, prefix: &str, limit: u32) -> Result<Vec<Tag>, AsyncError> {
        let query = TagQuery {
            name_matches: Some(format!("{prefix}*")),
            order: Some(TagOrder::Count),
            limit: Some(limit.clamp(1, 100)),
            ..Default::default()
        };
        self.tags(&query, None).await
    }

    pub async fn tags(
        &self,
        query: &TagQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Tag>, AsyncError> {
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(name) = &query.name_matches {
            if !name.trim().is_empty() {
                params.push(("search[name_matches]", name.clone()));
            }
        }
        if let Some(category) = query.category {
            params.push(("search[category]", category.value().to_string()));
        }
        if let Some(order) = query.order {
            params.push(("search[order]", order.as_str().to_string()));
        }
        if let Some(hide_empty) = query.hide_empty {
            params.push(("search[hide_empty]", hide_empty.to_string()));
        }
        if let Some(has_wiki) = query.has_wiki {
            params.push(("search[has_wiki]", has_wiki.to_string()));
        }
        if let Some(limit) = query.limit {
            params.push(("limit", limit.clamp(1, 320).to_string()));
        }
        params = Self::add_page(params, query.page)?;
        let req = self
            .http
            .get(format!("{}/tags.json", self.base_url))
            .query(&params);
        self.list(req, auth, "tags").await
    }

    pub async fn tag_aliases(
        &self,
        query: &TagRelationQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<TagRelation>, AsyncError> {
        self.tag_relations("tag_aliases", query, auth).await
    }

    pub async fn tag_implications(
        &self,
        query: &TagRelationQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<TagRelation>, AsyncError> {
        self.tag_relations("tag_implications", query, auth).await
    }

    async fn tag_relations(
        &self,
        endpoint: &'static str,
        query: &TagRelationQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<TagRelation>, AsyncError> {
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(value) = &query.name_matches {
            if !value.trim().is_empty() {
                params.push(("search[name_matches]", value.clone()));
            }
        }
        if let Some(value) = &query.antecedent_name {
            if !value.trim().is_empty() {
                params.push(("search[antecedent_name]", value.clone()));
            }
        }
        if let Some(value) = &query.consequent_name {
            if !value.trim().is_empty() {
                params.push(("search[consequent_name]", value.clone()));
            }
        }
        if let Some(category) = query.antecedent_category {
            params.push((
                "search[antecedent_tag_category]",
                category.value().to_string(),
            ));
        }
        if let Some(category) = query.consequent_category {
            params.push((
                "search[consequent_tag_category]",
                category.value().to_string(),
            ));
        }
        if let Some(value) = &query.creator_name {
            if !value.trim().is_empty() {
                params.push(("search[creator_name]", value.clone()));
            }
        }
        if let Some(value) = &query.approver_name {
            if !value.trim().is_empty() {
                params.push(("search[approver_name]", value.clone()));
            }
        }
        if let Some(value) = &query.status {
            if !value.trim().is_empty() {
                params.push(("search[status]", value.clone()));
            }
        }
        if let Some(order) = query.order {
            params.push(("search[order]", order.as_str().to_string()));
        }
        if let Some(limit) = query.limit {
            params.push(("limit", limit.clamp(1, 320).to_string()));
        }
        params = Self::add_page(params, query.page)?;
        let req = self
            .http
            .get(format!("{}/{endpoint}.json", self.base_url))
            .query(&params);
        self.list(req, auth, endpoint).await
    }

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
            .query(&[("group_by", "comment")])
            .query(&[("search[post_id]", post_id)])
            .query(&[("page", page.max(1)), ("limit", limit.clamp(1, 100))]);
        self.list(req, auth, "comments").await
    }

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
                ("comment[body]", body.trim().to_string()),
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

    pub async fn comment(&self, id: u64, auth: Option<Auth<'_>>) -> Result<Comment, AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .get(format!("{}/comments/{id}.json", self.base_url));
        self.json(req, auth).await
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
            .form(&[("comment[body]", body.trim().to_string())]);
        self.expect_ok(req, Some(auth)).await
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

    pub async fn delete_comment(&self, id: u64, auth: Auth<'_>) -> Result<(), AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .delete(format!("{}/comments/{id}.json", self.base_url));
        self.expect_ok(req, Some(auth)).await
    }

    pub async fn vote_comment(
        &self,
        comment_id: u64,
        score: i8,
        no_unvote: bool,
        auth: Auth<'_>,
    ) -> Result<CommentVoteResult, AsyncError> {
        if comment_id == 0 || !matches!(score, -1 | 1) {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .post(format!(
                "{}/comments/{comment_id}/votes.json",
                self.base_url
            ))
            .query(&[
                ("score", score.to_string()),
                ("no_unvote", no_unvote.to_string()),
            ]);
        self.json(req, Some(auth)).await
    }

    pub async fn delete_comment_vote(
        &self,
        comment_id: u64,
        auth: Auth<'_>,
    ) -> Result<(), AsyncError> {
        if comment_id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self.http.delete(format!(
            "{}/comments/{comment_id}/votes.json",
            self.base_url
        ));
        self.expect_ok(req, Some(auth)).await
    }

    pub async fn user(&self, id_or_name: &str, auth: Option<Auth<'_>>) -> Result<User, AsyncError> {
        let value = id_or_name.trim();
        if value.is_empty() {
            return Err(AsyncError::Invalid);
        }
        let req = self.http.get(format!(
            "{}/users/{}.json",
            self.base_url,
            encode_path_segment(value)
        ));
        self.json(req, auth).await
    }

    /// Verify the authenticated account through the protected `/users/me.json` endpoint.
    pub async fn verify(&self, auth: Auth<'_>) -> Result<Identity, AsyncError> {
        let req = self.http.get(format!("{}/users/me.json", self.base_url));
        let bytes = self
            .send(req, Some(auth))
            .await?
            .bytes()
            .await
            .map_err(network)?;
        parse_identity(&bytes)
    }

    /// Fetch the authenticated account's app-visible settings.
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

    /// Update changed whitelisted preferences, then refetch from the server.
    pub async fn update_settings(
        &self,
        id: u64,
        changes: &serde_json::Value,
        auth: Auth<'_>,
    ) -> Result<AccountSettings, AsyncError> {
        if id == 0 {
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

    /// List a Blep user's favorites. With no user ID, Blep uses the authenticated account.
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
            .query(&[("page", page.max(1)), ("limit", limit.clamp(1, 320))]);
        let req = match user_id {
            Some(id) => req.query(&[("user_id", id)]),
            None => req,
        };
        self.list(req, auth, "posts").await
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
        let entries: Vec<TagCountEntry> = self.list(req, None, "tags").await?;
        Ok(entries
            .into_iter()
            .filter_map(|entry| {
                let name = entry.name?;
                let count = entry.post_count?;
                (count >= 0).then_some((name, count as u64))
            })
            .collect())
    }

    pub async fn pool(&self, id: u64, auth: Option<Auth<'_>>) -> Result<Pool, AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self.http.get(format!("{}/pools/{id}.json", self.base_url));
        self.json(req, auth).await
    }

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
                .form(&[("post_id", id)])
        } else {
            self.http
                .delete(format!("{}/favorites/{id}.json", self.base_url))
        };
        self.expect_ok(req, Some(auth)).await
    }

    pub async fn notes(
        &self,
        query: &NoteQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Note>, AsyncError> {
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(value) = &query.body_matches {
            if !value.trim().is_empty() {
                params.push(("search[body_matches]", value.clone()));
            }
        }
        if let Some(post_id) = query.post_id {
            if post_id == 0 {
                return Err(AsyncError::Invalid);
            }
            params.push(("search[post_id]", post_id.to_string()));
        }
        if let Some(value) = &query.post_tags_match {
            if !value.trim().is_empty() {
                params.push(("search[post_tags_match]", value.clone()));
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
        if let Some(limit) = query.limit {
            params.push(("limit", limit.clamp(1, 320).to_string()));
        }
        let req = self
            .http
            .get(format!("{}/notes.json", self.base_url))
            .query(&params);
        self.list(req, auth, "notes").await
    }

    pub async fn create_note(
        &self,
        post_id: u64,
        edit: &NoteEdit,
        auth: Auth<'_>,
    ) -> Result<Note, AsyncError> {
        if post_id == 0 {
            return Err(AsyncError::Invalid);
        }
        Self::validate_note_edit(edit)?;
        let params = Self::note_form(edit)
            .into_iter()
            .chain([("note[post_id]", post_id.to_string())])
            .collect::<Vec<_>>();
        let req = self
            .http
            .post(format!("{}/notes.json", self.base_url))
            .form(&params);
        self.json(req, Some(auth)).await
    }

    pub async fn update_note(
        &self,
        id: u64,
        edit: &NoteEdit,
        auth: Auth<'_>,
    ) -> Result<Note, AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        Self::validate_note_edit(edit)?;
        let req = self
            .http
            .put(format!("{}/notes/{id}.json", self.base_url))
            .form(&Self::note_form(edit));
        self.json(req, Some(auth)).await
    }

    pub async fn delete_note(&self, id: u64, auth: Auth<'_>) -> Result<(), AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .delete(format!("{}/notes/{id}.json", self.base_url));
        self.expect_ok(req, Some(auth)).await
    }

    pub async fn revert_note(
        &self,
        id: u64,
        version_id: u64,
        auth: Auth<'_>,
    ) -> Result<(), AsyncError> {
        if id == 0 || version_id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .put(format!("{}/notes/{id}/revert.json", self.base_url))
            .form(&[("version_id", version_id.to_string())]);
        self.expect_ok(req, Some(auth)).await
    }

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
        self.list(req, auth, "pools").await
    }

    pub async fn create_pool(&self, draft: &PoolDraft, auth: Auth<'_>) -> Result<Pool, AsyncError> {
        let name = draft.name.trim();
        if name.is_empty() {
            return Err(AsyncError::Invalid);
        }
        let mut params: Vec<(&'static str, String)> = vec![
            ("pool[name]", name.to_string()),
            ("pool[description]", draft.description.clone()),
        ];
        if let Some(category) = draft.category {
            params.push(("pool[category]", category.as_str().to_string()));
        }
        if let Some(is_locked) = draft.is_locked {
            params.push((
                "pool[is_locked]",
                if is_locked { "1" } else { "0" }.to_string(),
            ));
        }
        let req = self
            .http
            .post(format!("{}/pools.json", self.base_url))
            .form(&params);
        self.json(req, Some(auth)).await
    }

    pub async fn update_pool(
        &self,
        id: u64,
        update: &PoolUpdate,
        auth: Auth<'_>,
    ) -> Result<Pool, AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(name) = &update.name {
            let name = name.trim();
            if name.is_empty() {
                return Err(AsyncError::Invalid);
            }
            params.push(("pool[name]", name.to_string()));
        }
        if let Some(description) = &update.description {
            params.push(("pool[description]", description.clone()));
        }
        if let Some(post_ids) = &update.post_ids {
            if post_ids.contains(&0) {
                return Err(AsyncError::Invalid);
            }
            let post_ids = post_ids
                .iter()
                .map(u64::to_string)
                .collect::<Vec<_>>()
                .join(" ");
            params.push(("pool[post_ids]", post_ids));
        }
        if let Some(is_active) = update.is_active {
            params.push((
                "pool[is_active]",
                if is_active { "1" } else { "0" }.to_string(),
            ));
        }
        if let Some(category) = update.category {
            params.push(("pool[category]", category.as_str().to_string()));
        }
        if params.is_empty() {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .put(format!("{}/pools/{id}.json", self.base_url))
            .form(&params);
        self.json(req, Some(auth)).await
    }

    pub async fn revert_pool(
        &self,
        id: u64,
        version_id: u64,
        auth: Auth<'_>,
    ) -> Result<(), AsyncError> {
        if id == 0 || version_id == 0 {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .put(format!("{}/pools/{id}/revert.json", self.base_url))
            .form(&[("version_id", version_id.to_string())]);
        self.expect_ok(req, Some(auth)).await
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
        self.expect_ok(req, Some(auth)).await
    }

    /// Upload a post from a direct URL. Blep downloads the file from that URL.
    pub async fn upload_from_url(
        &self,
        draft: &UploadDraft,
        direct_url: &str,
        auth: Auth<'_>,
    ) -> Result<UploadResult, AsyncError> {
        let direct_url = direct_url.trim();
        if direct_url.is_empty() {
            return Err(AsyncError::Invalid);
        }
        let mut fields = Self::upload_fields(draft)?;
        fields.push(("upload[direct_url]", direct_url.to_string()));
        let req = self
            .http
            .post(format!("{}/uploads.json", self.base_url))
            .form(&fields);
        self.upload_result(req, auth).await
    }

    /// Upload a local file as multipart form data.
    pub async fn upload_file(
        &self,
        draft: &UploadDraft,
        path: &Path,
        auth: Auth<'_>,
    ) -> Result<UploadResult, AsyncError> {
        let fields = Self::upload_fields(draft)?;
        let mut form = Form::new();
        for (name, value) in fields {
            form = form.text(name, value);
        }
        form = form.file("upload[file]", path).await?;
        let req = self
            .http
            .post(format!("{}/uploads.json", self.base_url))
            .multipart(form);
        self.upload_result(req, auth).await
    }

    pub async fn post_flags(
        &self,
        query: &PostFlagQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<PostFlag>, AsyncError> {
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(post_id) = query.post_id {
            if post_id == 0 {
                return Err(AsyncError::Invalid);
            }
            params.push(("search[post_id]", post_id.to_string()));
        }
        if let Some(creator_id) = query.creator_id {
            if creator_id == 0 {
                return Err(AsyncError::Invalid);
            }
            params.push(("search[creator_id]", creator_id.to_string()));
        }
        if let Some(creator_name) = &query.creator_name {
            if !creator_name.trim().is_empty() {
                params.push(("search[creator_name]", creator_name.trim().to_string()));
            }
        }
        if let Some(limit) = query.limit {
            params.push(("limit", limit.clamp(1, 320).to_string()));
        }
        params = Self::add_page(params, query.page)?;
        let req = self
            .http
            .get(format!("{}/post_flags.json", self.base_url))
            .query(&params);
        self.list(req, auth, "post_flags").await
    }

    pub async fn create_post_flag(
        &self,
        draft: &PostFlagDraft,
        auth: Auth<'_>,
    ) -> Result<PostFlag, AsyncError> {
        if draft.post_id == 0 || draft.reason_name.trim().is_empty() || draft.parent_id == Some(0) {
            return Err(AsyncError::Invalid);
        }
        let mut params: Vec<(&'static str, String)> = vec![
            ("post_flag[post_id]", draft.post_id.to_string()),
            (
                "post_flag[reason_name]",
                draft.reason_name.trim().to_string(),
            ),
        ];
        if let Some(parent_id) = draft.parent_id {
            params.push(("post_flag[parent_id]", parent_id.to_string()));
        }
        let req = self
            .http
            .post(format!("{}/post_flags.json", self.base_url))
            .form(&params);
        self.json(req, Some(auth)).await
    }

    pub async fn update_post(
        &self,
        id: u64,
        update: &PostUpdate,
        auth: Auth<'_>,
    ) -> Result<(), AsyncError> {
        if id == 0 {
            return Err(AsyncError::Invalid);
        }
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(value) = &update.tag_string_diff {
            params.push(("post[tag_string_diff]", value.clone()));
        }
        if let Some(value) = &update.tag_string {
            params.push(("post[tag_string]", value.clone()));
        }
        if let Some(value) = &update.old_tag_string {
            params.push(("post[old_tag_string]", value.clone()));
        }
        if let Some(value) = &update.source_diff {
            params.push(("post[source_diff]", value.clone()));
        }
        if let Some(value) = &update.source {
            params.push(("post[source]", value.clone()));
        }
        if let Some(value) = &update.old_source {
            params.push(("post[old_source]", value.clone()));
        }
        if let Some(parent_id) = update.parent_id {
            if parent_id == 0 {
                return Err(AsyncError::Invalid);
            }
            params.push(("post[parent_id]", parent_id.to_string()));
        }
        if let Some(parent_id) = update.old_parent_id {
            if parent_id == 0 {
                return Err(AsyncError::Invalid);
            }
            params.push(("post[old_parent_id]", parent_id.to_string()));
        }
        if let Some(description) = &update.description {
            params.push(("post[description]", description.clone()));
        }
        if let Some(description) = &update.old_description {
            params.push(("post[old_description]", description.clone()));
        }
        if let Some(rating) = &update.rating {
            params.push(("post[rating]", Self::rating_param(rating)?));
        }
        if let Some(rating) = &update.old_rating {
            params.push(("post[old_rating]", Self::rating_param(rating)?));
        }
        if let Some(value) = update.is_rating_locked {
            params.push(("post[is_rating_locked]", value.to_string()));
        }
        if let Some(value) = update.is_note_locked {
            params.push(("post[is_note_locked]", value.to_string()));
        }
        if let Some(value) = update.has_embedded_notes {
            params.push(("post[has_embedded_notes]", value.to_string()));
        }
        if let Some(value) = &update.edit_reason {
            params.push(("post[edit_reason]", value.clone()));
        }
        if params.is_empty() {
            return Err(AsyncError::Invalid);
        }
        let req = self
            .http
            .patch(format!("{}/posts/{id}.json", self.base_url))
            .form(&params);
        self.expect_ok(req, Some(auth)).await
    }
}

#[derive(Deserialize)]
struct TagCountEntry {
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    post_count: Option<i64>,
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

fn parse_identity(body: &[u8]) -> Result<Identity, AsyncError> {
    let value: serde_json::Value = serde_json::from_slice(body)?;
    let id = value
        .get("id")
        .and_then(serde_json::Value::as_u64)
        .filter(|id| *id > 0);
    let name = value
        .get("name")
        .and_then(serde_json::Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    match id {
        Some(id) if !name.is_empty() && !name.eq_ignore_ascii_case("anonymous") => Ok(Identity {
            id,
            name: name.to_owned(),
        }),
        _ => Err(AsyncError::AuthenticationFailed),
    }
}

fn parse_comment_value(value: serde_json::Value) -> Result<Comment, AsyncError> {
    if value.get("success").and_then(serde_json::Value::as_bool) == Some(false) {
        return Err(AsyncError::Rejected);
    }
    let target = match value.get("comment") {
        Some(inner) if !inner.is_null() => inner.clone(),
        _ => value,
    };
    Ok(serde_json::from_value(target)?)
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
        params.push(("search[category]", category.as_str().to_string()));
    }
    if let Some(order) = query.order {
        params.push(("search[order]", order.as_str().to_string()));
    }
    if let Some(limit) = query.limit {
        params.push(("limit", limit.clamp(1, 320).to_string()));
    }
    params = AsyncClient::add_page(params, query.page)?;
    Ok(params)
}

fn encode_path_segment(value: &str) -> String {
    let mut encoded = String::new();
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b'~') {
            encoded.push(byte as char);
        } else {
            encoded.push_str(&format!("%{byte:02X}"));
        }
    }
    encoded
}

#[cfg(test)]
mod tests {
    use super::*;
    #[cfg(feature = "blocking")]
    use crate::{Client, Error};

    #[test]
    fn base_url_rejects_insecure_or_ambiguous_origins() {
        for url in [
            "http://blep.art",
            "http://localhost",
            "http://127.0.0.2",
            "http://127.1",
            "https:///blep.art",
            "https://",
            "https://demo@blep.art",
            "https://@blep.art",
            "https://blep.art?",
            "https://blep.art#",
        ] {
            assert!(
                matches!(
                    AsyncClient::with_base_url("test", url),
                    Err(AsyncError::Invalid)
                ),
                "accepted {url}"
            );
        }
        assert!(AsyncClient::with_base_url("test", "https://blep.art/api///").is_ok());
        assert!(AsyncClient::with_base_url("test", "http://127.0.0.1:1234").is_ok());
    }

    #[test]
    fn identity_requires_numeric_non_anonymous_user() {
        let identity = parse_identity(br#"{"id": 34, "name": "someone"}"#).unwrap();
        assert_eq!(identity.id, 34);
        assert_eq!(identity.name, "someone");
        for body in [
            &br#"{"id": null, "name": "Anonymous"}"#[..],
            &br#"{"id": 0, "name": "someone"}"#[..],
            &br#"{"id": 12, "name": "anonymous"}"#[..],
            &br#"{"id": 12, "name": " "}"#[..],
            &br#"{"name": "someone"}"#[..],
        ] {
            assert!(matches!(
                parse_identity(body),
                Err(AsyncError::AuthenticationFailed)
            ));
        }
        assert!(matches!(
            parse_identity(b"not json"),
            Err(AsyncError::Decode(_))
        ));
    }

    #[test]
    fn comment_response_accepts_direct_enveloped_and_rejected_shapes() {
        let comment = r#"{"id": 5, "post_id": 9, "creator_id": 7, "creator_name": "a", "created_at": "now", "score": 1, "is_hidden": false, "body": "hi"}"#;
        let direct: serde_json::Value = serde_json::from_str(comment).unwrap();
        assert_eq!(parse_comment_value(direct).unwrap().id, 5);
        let enveloped: serde_json::Value =
            serde_json::from_str(&format!(r#"{{"comment": {comment}}}"#)).unwrap();
        assert_eq!(parse_comment_value(enveloped).unwrap().id, 5);
        let rejected: serde_json::Value =
            serde_json::from_str(r#"{"success": false, "reason": "nope"}"#).unwrap();
        assert!(matches!(
            parse_comment_value(rejected),
            Err(AsyncError::Rejected)
        ));
    }

    #[cfg(feature = "blocking")]
    #[test]
    fn tag_counts_validate_batch_before_sending() {
        let client = Client::new("Exyz/0.1.0 (test)").unwrap();
        assert!(client.tag_counts(&[]).unwrap().is_empty());
        let too_many = vec!["tag".to_owned(); 101];
        assert!(matches!(client.tag_counts(&too_many), Err(Error::Invalid)));
    }

    #[test]
    fn authentication_error_reports_401() {
        assert_eq!(AsyncError::AuthenticationFailed.status(), Some(401));
        assert_eq!(AsyncError::Status(503).status(), Some(503));
        assert_eq!(AsyncError::Invalid.status(), None);
    }

    #[cfg(feature = "blocking")]
    #[test]
    fn settings_requests_validate_before_sending() {
        let client = Client::new("Exyz/0.1.0 (test)").unwrap();
        let empty = Auth {
            username: "",
            api_key: "",
        };
        assert!(matches!(client.settings(empty), Err(Error::Invalid)));
        let auth = Auth {
            username: "blep-user",
            api_key: "key",
        };
        assert!(matches!(
            client.update_settings(0, &serde_json::json!({}), auth),
            Err(Error::Invalid)
        ));
        assert!(matches!(
            client.update_settings(1, &serde_json::json!([]), auth),
            Err(Error::Invalid)
        ));
        assert!(matches!(
            client.update_settings(1, &serde_json::json!({"profile_about": null}), auth),
            Err(Error::Invalid)
        ));
    }

    #[test]
    fn pool_query_params_serialize_filters_pagination_and_limit() {
        let params = pool_query_params(&PoolQuery {
            name_matches: Some("comic".into()),
            description_matches: Some("desc".into()),
            category: Some(crate::model::PoolCategory::Collection),
            order: Some(crate::model::PoolOrder::Name),
            limit: Some(20),
            page: PostPage::Number(2),
            ..Default::default()
        })
        .unwrap();
        assert_eq!(
            params,
            vec![
                ("search[name_matches]", "comic".to_string()),
                ("search[description_matches]", "desc".to_string()),
                ("search[category]", "collection".to_string()),
                ("search[order]", "name".to_string()),
                ("limit", "20".to_string()),
                ("page", "2".to_string()),
            ]
        );
        for page in [PostPage::Before(0), PostPage::After(0)] {
            assert!(matches!(
                pool_query_params(&PoolQuery {
                    page,
                    ..Default::default()
                }),
                Err(AsyncError::Invalid)
            ));
        }
    }

    #[cfg(feature = "blocking")]
    #[test]
    fn pool_query_rejects_zero_cursor_page() {
        assert_eq!(PoolQuery::default().page, PostPage::First);
        let client = Client::new("Exyz/0.1.0 (test)").unwrap();
        assert!(matches!(
            client.pools(
                &PoolQuery {
                    page: PostPage::Before(0),
                    ..Default::default()
                },
                None
            ),
            Err(Error::Invalid)
        ));
    }
}
