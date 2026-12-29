#[cfg(feature = "async")]
use std::{
    path::Path,
    sync::Arc,
    time::{Duration, SystemTime},
};

#[cfg(feature = "async")]
use reqwest::{
    header::{HeaderMap, HeaderValue, AUTHORIZATION, RETRY_AFTER, USER_AGENT},
    multipart::Form,
    redirect::Policy,
    Client as HttpClient, RequestBuilder, Response,
};
use serde::de::DeserializeOwned;
#[cfg(feature = "async")]
use serde::Deserialize;

use crate::error::AsyncError;
#[cfg(feature = "async")]
use crate::{
    config::{validate_base_url, without_trailing_slash},
    limiter::{AsyncRateLimiter, FifoRateLimiter},
    post::{Post, RawPost},
    resources::{
        CommentVoteResult, Note, NoteEdit, NoteQuery, Page, PoolDraft, PoolQuery, PoolUpdate,
        PostFlag, PostFlagDraft, PostFlagQuery, PostUpdate, Tag, TagQuery, TagRelation,
        TagRelationQuery, UploadDraft, UploadResult, User, VoteResult,
    },
    settings::{parse_account_settings, patch_form, AccountSettings},
    ClientConfig, Comment,
};

/// An e621 artwork pool with post IDs in the site's series order.
#[derive(Debug, serde::Deserialize, serde::Serialize)]
pub struct Pool {
    pub id: u64,
    pub name: String,
    #[serde(default)]
    pub created_at: Option<String>,
    #[serde(default)]
    pub updated_at: Option<String>,
    #[serde(default)]
    pub creator_id: Option<u64>,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub is_active: bool,
    #[serde(default)]
    pub post_ids: Vec<u64>,
    #[serde(default)]
    pub category: String,
    #[serde(default)]
    pub creator_name: Option<String>,
    #[serde(default)]
    pub post_count: u64,
}
#[cfg(feature = "async")]
const REQUEST_TIMEOUT: Duration = Duration::from_secs(30);
#[cfg(feature = "async")]
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
#[cfg(feature = "async")]
const RATE_INTERVAL: Duration = Duration::from_secs(1);
#[cfg(feature = "async")]
const MAX_SEARCH_LIMIT: u32 = 320;
#[cfg(feature = "async")]
const SUGGESTION_LIMIT: u32 = 20;

#[derive(Clone, Copy, Debug, serde::Serialize)]
#[serde(rename_all = "lowercase")]
pub enum PopularScale {
    Day,
    Week,
    Month,
}

/// Native asynchronous client for the e621 API.
#[cfg(feature = "async")]
#[derive(Clone)]
pub struct AsyncClient {
    http: HttpClient,
    limiter: Arc<dyn AsyncRateLimiter>,
    destinations: Arc<Destinations>,
}

#[cfg(feature = "async")]
struct Destinations {
    base_url: String,
    origin: String,
    safe_origin: Option<String>,
    static_media_base: Option<String>,
}

#[cfg(feature = "async")]
impl AsyncClient {
    /// Connect to e621 with e926 for safe popular and the e621 static media base.
    pub fn new(user_agent: &str) -> Result<Self, AsyncError> {
        Self::with_config(user_agent, ClientConfig::e621())
    }

    /// Connect to a Site with no separate safe or static media destination.
    pub fn with_base_url(user_agent: &str, base_url: &str) -> Result<Self, AsyncError> {
        Self::with_config(user_agent, ClientConfig::new(base_url))
    }

    /// Validate the configured destinations and construct the client.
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
            return Err(AsyncError::InvalidUserAgent);
        }
        let header_value = HeaderValue::from_bytes(user_agent.as_bytes())
            .map_err(|_| AsyncError::InvalidUserAgent)?;

        let base_url = validate_base_url(&config.base_url, allow_loopback)?;
        let origin = base_url.origin().ascii_serialization();
        let safe_origin = config
            .safe_origin
            .as_deref()
            .map(|url| validate_base_url(url, allow_loopback))
            .transpose()?;
        let static_media_base = config
            .static_media_base
            .as_deref()
            .map(|url| validate_base_url(url, allow_loopback))
            .transpose()?;

        let mut headers = HeaderMap::new();
        headers.insert(USER_AGENT, header_value);

        let http = HttpClient::builder()
            .default_headers(headers)
            .timeout(REQUEST_TIMEOUT)
            .connect_timeout(CONNECT_TIMEOUT)
            .redirect(Policy::none())
            .retry(reqwest::retry::never())
            .build()
            .map_err(map_reqwest_error)?;

        Ok(Self {
            http,
            limiter: config
                .limiter
                .unwrap_or_else(|| Arc::new(FifoRateLimiter::new(RATE_INTERVAL))),
            destinations: Arc::new(Destinations {
                base_url: without_trailing_slash(base_url),
                origin,
                safe_origin: safe_origin.map(without_trailing_slash),
                static_media_base: static_media_base.map(without_trailing_slash),
            }),
        })
    }

    /// Replace the pacing hook for this client and its future clones.
    pub fn with_rate_limiter(mut self, limiter: Arc<dyn AsyncRateLimiter>) -> Self {
        self.limiter = limiter;
        self
    }

    pub async fn search(
        &self,
        tags: &str,
        page: u32,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, AsyncError> {
        self.search_page(tags, Page::Number(page), limit, auth)
            .await
    }

    pub async fn search_page(
        &self,
        tags: &str,
        page: Page,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, AsyncError> {
        let mut request = self
            .http
            .get(format!("{}/posts.json", self.destinations.base_url))
            .query(&[("tags", tags)])
            .query(&[
                ("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()),
                ("mode", "extended".into()),
                ("v2", "true".into()),
            ]);
        if let Some(page) = Self::page_param(page)? {
            request = request.query(&[("page", page)]);
        }
        self.post_list(with_auth(request, auth)).await
    }

    /// The site's single calendar leaderboard containing the given YYYY-MM-DD date.
    /// Safe boards use the configured safe destination when present and only return safe posts.
    pub async fn popular(
        &self,
        date: &str,
        scale: PopularScale,
        safe_only: bool,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, AsyncError> {
        let base = if safe_only {
            self.destinations
                .safe_origin
                .as_deref()
                .unwrap_or(&self.destinations.base_url)
        } else {
            &self.destinations.base_url
        };
        let request = self
            .http
            .get(format!("{base}/popular.json"))
            .query(&[("date", date), ("mode", "extended"), ("v2", "true")])
            .query(&[("scale", scale)]);
        let mut posts = self.post_list(with_auth(request, auth)).await?;
        if safe_only {
            posts.retain(|post| post.rating == "s");
        }
        Ok(posts)
    }

    async fn post_list(&self, request: RequestBuilder) -> Result<Vec<Post>, AsyncError> {
        let response = self.send_checked(request).await?;
        let body = response.bytes().await.map_err(map_reqwest_error)?;
        parse_post_list(
            body.as_ref(),
            self.destinations.static_media_base.as_deref(),
        )
    }

    pub async fn post(&self, id: u64, auth: Option<(&str, &str)>) -> Result<Post, AsyncError> {
        let request = self
            .http
            .get(format!("{}/posts/{id}.json", self.destinations.base_url))
            .query(&[("mode", "extended"), ("v2", "true")]);
        let response = self.send_checked(with_auth(request, auth)).await?;
        let body = response.bytes().await.map_err(map_reqwest_error)?;
        let raw: RawPost = parse_json(body.as_ref())?;
        Ok(Post::from_raw(
            raw,
            self.destinations.static_media_base.as_deref(),
        ))
    }

    pub async fn pool(&self, id: u64, auth: Option<(&str, &str)>) -> Result<Pool, AsyncError> {
        let request = self
            .http
            .get(format!("{}/pools/{id}.json", self.destinations.base_url));
        let response = self.send_checked(with_auth(request, auth)).await?;
        parse_json(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    /// Resolve public avatar previews for one page of authors in two batch requests.
    pub async fn avatar_previews(
        &self,
        ids: &[u64],
        safe_only: bool,
    ) -> Result<std::collections::HashMap<u64, String>, AsyncError> {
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
            return Err(AsyncError::RequestRejected);
        }
        let user_ids = ids.iter().map(u64::to_string).collect::<Vec<_>>().join(",");
        let request = self
            .http
            .get(format!("{}/users.json", self.destinations.base_url))
            .query(&[("search[id]", user_ids.as_str()), ("limit", "100")]);
        let response = self
            .send_checked(request)
            .await?
            .bytes()
            .await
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
            .search(&tags, 1, avatars.len() as u32, None)
            .await?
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
    pub async fn comments(
        &self,
        post_id: u64,
        page: u32,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Comment>, AsyncError> {
        let request = self
            .http
            .get(format!("{}/comments.json", self.destinations.base_url))
            .query(&[("group_by", "comment")])
            .query(&[("search[post_id]", post_id)])
            .query(&[
                ("page", page.max(1)),
                ("limit", limit.clamp(1, MAX_SEARCH_LIMIT)),
            ]);
        let body = self
            .send_checked(with_auth(request, auth))
            .await?
            .bytes()
            .await
            .map_err(map_reqwest_error)?;
        parse_json(&body)
    }

    /// Submit once. A timeout can mean the server accepted the comment; don't automatically retry.
    pub async fn create_comment(
        &self,
        post_id: u64,
        body: &str,
        auth: (&str, &str),
    ) -> Result<Comment, AsyncError> {
        let body = body.trim();
        if body.is_empty() {
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .post(format!("{}/comments.json", self.destinations.base_url))
            .form(&[
                ("comment[post_id]", post_id.to_string().as_str()),
                ("comment[body]", body),
            ]);
        let response = self
            .send_checked(with_auth(request, Some(auth)))
            .await?
            .bytes()
            .await
            .map_err(map_reqwest_error)?;
        let comment: Comment = parse_json(&response)?;
        if comment.post_id != post_id || comment.id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        Ok(comment)
    }

    pub async fn set_favorite(
        &self,
        id: u64,
        enabled: bool,
        auth: (&str, &str),
    ) -> Result<(), AsyncError> {
        let request = if enabled {
            self.http
                .post(format!("{}/favorites.json", self.destinations.base_url))
                .form(&[("post_id", id.to_string())])
        } else {
            self.http.delete(format!(
                "{}/favorites/{id}.json",
                self.destinations.base_url
            ))
        };
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        let body = response.bytes().await.map_err(map_reqwest_error)?;
        ensure_not_rejected(body.as_ref())
    }

    /// Look up public usage totals for a single batch of exact tag names.
    pub async fn tag_counts(
        &self,
        names: &[String],
    ) -> Result<std::collections::HashMap<String, u64>, AsyncError> {
        if names.is_empty() {
            return Ok(Default::default());
        }
        if names.len() > 100 {
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .get(format!("{}/tags.json", self.destinations.base_url))
            .query(&[("search[name]", names.join(",").as_str()), ("limit", "100")]);
        let bytes = self
            .send_checked(request)
            .await?
            .bytes()
            .await
            .map_err(map_reqwest_error)?;
        let entries: Vec<TagEntry> = parse_json(&bytes)?;
        Ok(entries
            .into_iter()
            .filter_map(|entry| Some((entry.name?, entry.count?)))
            .collect())
    }

    pub async fn suggestions(&self, prefix: &str) -> Result<Vec<String>, AsyncError> {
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

        let request = self
            .http
            .get(format!("{}/tags.json", self.destinations.base_url))
            .query(&query);
        let response = self.send_checked(request).await?;
        let body = response.bytes().await.map_err(map_reqwest_error)?;
        parse_suggestions(body.as_ref())
    }

    pub async fn account_avatar(
        &self,
        auth: (&str, &str),
        safe_only: bool,
    ) -> Result<Option<String>, AsyncError> {
        #[derive(Deserialize)]
        struct Profile {
            avatar_id: Option<u64>,
        }
        let request = self
            .http
            .get(format!("{}/users/me.json", self.destinations.base_url));
        let bytes = self
            .send_checked(with_auth(request, Some(auth)))
            .await?
            .bytes()
            .await
            .map_err(map_reqwest_error)?;
        let profile: Profile = parse_json(&bytes)?;
        let Some(id) = profile.avatar_id else {
            return Ok(None);
        };
        let post = self.post(id, Some(auth)).await?;
        Ok(
            (!post.preview.is_empty() && (!safe_only || post.rating == "s"))
                .then_some(post.preview),
        )
    }

    /// Fetch the authenticated account's app-visible settings.
    pub async fn settings(&self, auth: (&str, &str)) -> Result<AccountSettings, AsyncError> {
        let request = self
            .http
            .get(format!("{}/users/me.json", self.destinations.base_url));
        let bytes = self
            .send_checked(with_auth(request, Some(auth)))
            .await?
            .bytes()
            .await
            .map_err(map_reqwest_error)?;
        parse_account_settings(bytes.as_ref())
    }

    /// Update changed whitelisted preferences, then refetch from the server.
    pub async fn update_settings(
        &self,
        id: u64,
        changes: &serde_json::Value,
        auth: (&str, &str),
    ) -> Result<AccountSettings, AsyncError> {
        let form = patch_form(changes)?;
        if !form.is_empty() {
            let request = self
                .http
                .patch(format!("{}/users/{id}.json", self.destinations.base_url))
                .form(&form);
            let body = self
                .send_checked(with_auth(request, Some(auth)))
                .await?
                .bytes()
                .await
                .map_err(map_reqwest_error)?;
            ensure_not_rejected(body.as_ref())?;
        }
        let settings = self.settings(auth).await?;
        if settings.id != id {
            return Err(AsyncError::RequestRejected);
        }
        Ok(settings)
    }

    pub async fn verify(&self, auth: (&str, &str)) -> Result<(), AsyncError> {
        let request = self
            .http
            .get(format!("{}/users/me.json", self.destinations.base_url));
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        let body = response.bytes().await.map_err(map_reqwest_error)?;
        check_identity(body.as_ref())
    }

    pub async fn favorites(
        &self,
        user_id: Option<u64>,
        page: u32,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, AsyncError> {
        if user_id == Some(0) || (user_id.is_none() && auth.is_none()) {
            return Err(AsyncError::RequestRejected);
        }
        let mut params: Vec<(&'static str, String)> = vec![
            ("page", page.max(1).to_string()),
            ("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()),
            ("mode", "extended".into()),
            ("v2", "true".into()),
        ];
        if let Some(user_id) = user_id {
            params.push(("user_id", user_id.to_string()));
        }
        let request = self
            .http
            .get(format!("{}/favorites.json", self.destinations.base_url))
            .query(&params);
        self.post_list(with_auth(request, auth)).await
    }

    pub async fn tags(
        &self,
        query: &TagQuery,
        auth: Option<(&str, &str)>,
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
        if let Some(has_artist) = query.has_artist {
            params.push(("search[has_artist]", has_artist.to_string()));
        }
        if let Some(limit) = query.limit {
            params.push(("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()));
        }
        if let Some(page) = Self::page_param(query.page)? {
            params.push(("page", page));
        }
        self.get_list("/tags.json", &params, auth, "tags").await
    }

    pub async fn tag_aliases(
        &self,
        query: &TagRelationQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<TagRelation>, AsyncError> {
        self.tag_relations("/tag_aliases.json", query, auth, "tag_aliases")
            .await
    }

    pub async fn tag_implications(
        &self,
        query: &TagRelationQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<TagRelation>, AsyncError> {
        self.tag_relations("/tag_implications.json", query, auth, "tag_implications")
            .await
    }

    async fn tag_relations(
        &self,
        path: &str,
        query: &TagRelationQuery,
        auth: Option<(&str, &str)>,
        envelope: &str,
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
        if let Some(categories) = &query.antecedent_categories {
            if categories.is_empty() {
                return Err(AsyncError::RequestRejected);
            }
            let values = categories
                .iter()
                .map(|category| category.value().to_string())
                .collect::<Vec<_>>()
                .join(",");
            params.push(("search[antecedent_tag_category]", values));
        }
        if let Some(categories) = &query.consequent_categories {
            if categories.is_empty() {
                return Err(AsyncError::RequestRejected);
            }
            let values = categories
                .iter()
                .map(|category| category.value().to_string())
                .collect::<Vec<_>>()
                .join(",");
            params.push(("search[consequent_tag_category]", values));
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
            params.push(("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()));
        }
        if let Some(page) = Self::page_param(query.page)? {
            params.push(("page", page));
        }
        self.get_list(path, &params, auth, envelope).await
    }

    pub async fn notes(
        &self,
        query: &NoteQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Note>, AsyncError> {
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(value) = &query.body_matches {
            if !value.trim().is_empty() {
                params.push(("search[body_matches]", value.clone()));
            }
        }
        if let Some(post_id) = query.post_id {
            if post_id == 0 {
                return Err(AsyncError::RequestRejected);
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
                return Err(AsyncError::RequestRejected);
            }
            params.push(("search[creator_id]", creator_id.to_string()));
        }
        if let Some(is_active) = query.is_active {
            params.push(("search[is_active]", is_active.to_string()));
        }
        if let Some(limit) = query.limit {
            params.push(("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()));
        }
        self.get_list("/notes.json", &params, auth, "notes").await
    }

    pub async fn create_note(
        &self,
        post_id: u64,
        edit: &NoteEdit,
        auth: (&str, &str),
    ) -> Result<Note, AsyncError> {
        if post_id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let mut params = Self::note_form(edit)?;
        params.push(("note[post_id]".into(), post_id.to_string()));
        let request = self
            .http
            .post(format!("{}/notes.json", self.destinations.base_url))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        parse_json(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn update_note(
        &self,
        id: u64,
        edit: &NoteEdit,
        auth: (&str, &str),
    ) -> Result<Note, AsyncError> {
        if id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let params = Self::note_form(edit)?;
        let request = self
            .http
            .put(format!("{}/notes/{id}.json", self.destinations.base_url))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        parse_json(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn delete_note(&self, id: u64, auth: (&str, &str)) -> Result<(), AsyncError> {
        if id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .delete(format!("{}/notes/{id}.json", self.destinations.base_url));
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        ensure_not_rejected(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn revert_note(
        &self,
        id: u64,
        version_id: u64,
        auth: (&str, &str),
    ) -> Result<(), AsyncError> {
        if id == 0 || version_id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .put(format!(
                "{}/notes/{id}/revert.json",
                self.destinations.base_url
            ))
            .form(&[("version_id", version_id.to_string())]);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        ensure_not_rejected(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn pools(
        &self,
        query: &PoolQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Pool>, AsyncError> {
        let params = pool_query_params(query)?;
        self.get_list("/pools.json", &params, auth, "pools").await
    }

    pub async fn create_pool(
        &self,
        draft: &PoolDraft,
        auth: (&str, &str),
    ) -> Result<Pool, AsyncError> {
        let name = draft.name.trim();
        if name.is_empty() {
            return Err(AsyncError::RequestRejected);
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
        let request = self
            .http
            .post(format!("{}/pools.json", self.destinations.base_url))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        parse_json(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn update_pool(
        &self,
        id: u64,
        update: &PoolUpdate,
        auth: (&str, &str),
    ) -> Result<Pool, AsyncError> {
        if id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(name) = &update.name {
            let name = name.trim();
            if name.is_empty() {
                return Err(AsyncError::RequestRejected);
            }
            params.push(("pool[name]", name.to_string()));
        }
        if let Some(description) = &update.description {
            params.push(("pool[description]", description.clone()));
        }
        if let Some(post_ids) = &update.post_ids {
            if post_ids.contains(&0) {
                return Err(AsyncError::RequestRejected);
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
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .put(format!("{}/pools/{id}.json", self.destinations.base_url))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        parse_json(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn revert_pool(
        &self,
        id: u64,
        version_id: u64,
        auth: (&str, &str),
    ) -> Result<(), AsyncError> {
        if id == 0 || version_id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .put(format!(
                "{}/pools/{id}/revert.json",
                self.destinations.base_url
            ))
            .form(&[("version_id", version_id.to_string())]);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        ensure_not_rejected(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn post_flags(
        &self,
        query: &PostFlagQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<PostFlag>, AsyncError> {
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(post_id) = query.post_id {
            if post_id == 0 {
                return Err(AsyncError::RequestRejected);
            }
            params.push(("search[post_id]", post_id.to_string()));
        }
        if let Some(creator_id) = query.creator_id {
            if creator_id == 0 {
                return Err(AsyncError::RequestRejected);
            }
            params.push(("search[creator_id]", creator_id.to_string()));
        }
        if let Some(value) = &query.creator_name {
            if !value.trim().is_empty() {
                params.push(("search[creator_name]", value.trim().to_string()));
            }
        }
        if let Some(value) = &query.reason_matches {
            if !value.trim().is_empty() {
                params.push(("search[reason_matches]", value.trim().to_string()));
            }
        }
        if let Some(value) = &query.post_tags_match {
            if !value.trim().is_empty() {
                params.push(("search[post_tags_match]", value.trim().to_string()));
            }
        }
        if let Some(is_resolved) = query.is_resolved {
            params.push(("search[is_resolved]", is_resolved.to_string()));
        }
        if let Some(order) = &query.order {
            if !order.trim().is_empty() {
                params.push(("search[order]", order.trim().to_string()));
            }
        }
        if let Some(limit) = query.limit {
            params.push(("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()));
        }
        if let Some(page) = Self::page_param(query.page)? {
            params.push(("page", page));
        }
        self.get_list("/post_flags.json", &params, auth, "post_flags")
            .await
    }

    pub async fn create_post_flag(
        &self,
        draft: &PostFlagDraft,
        auth: (&str, &str),
    ) -> Result<PostFlag, AsyncError> {
        if draft.post_id == 0 || draft.reason_name.trim().is_empty() || draft.parent_id == Some(0) {
            return Err(AsyncError::RequestRejected);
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
        if let Some(note) = &draft.note {
            params.push(("post_flag[note]", note.clone()));
        }
        let request = self
            .http
            .post(format!("{}/post_flags.json", self.destinations.base_url))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        parse_json(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn vote(
        &self,
        post_id: u64,
        score: i8,
        no_unvote: bool,
        auth: (&str, &str),
    ) -> Result<VoteResult, AsyncError> {
        if post_id == 0 || !matches!(score, -1 | 1) {
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .post(format!(
                "{}/posts/{post_id}/votes.json",
                self.destinations.base_url
            ))
            .query(&[
                ("score", score.to_string()),
                ("no_unvote", no_unvote.to_string()),
            ]);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        parse_json(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn delete_vote(&self, post_id: u64, auth: (&str, &str)) -> Result<(), AsyncError> {
        if post_id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let request = self.http.delete(format!(
            "{}/posts/{post_id}/votes.json",
            self.destinations.base_url
        ));
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        ensure_not_rejected(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    /// Upload a post from a direct URL. e621 downloads the file from that URL.
    pub async fn upload_from_url(
        &self,
        draft: &UploadDraft,
        direct_url: &str,
        auth: (&str, &str),
    ) -> Result<UploadResult, AsyncError> {
        let direct_url = direct_url.trim();
        if direct_url.is_empty() {
            return Err(AsyncError::RequestRejected);
        }
        let mut fields = Self::upload_fields(draft)?;
        fields.push(("upload[direct_url]", direct_url.to_string()));
        let request = self
            .http
            .post(format!("{}/uploads.json", self.destinations.base_url))
            .form(&fields);
        self.upload_result(request, auth).await
    }

    /// Upload a local file as multipart form data.
    pub async fn upload_file(
        &self,
        draft: &UploadDraft,
        path: &Path,
        auth: (&str, &str),
    ) -> Result<UploadResult, AsyncError> {
        let fields = Self::upload_fields(draft)?;
        let mut form = Form::new();
        for (name, value) in fields {
            form = form.text(name, value);
        }
        form = form.file("upload[file]", path).await?;
        let request = self
            .http
            .post(format!("{}/uploads.json", self.destinations.base_url))
            .multipart(form);
        self.upload_result(request, auth).await
    }

    pub async fn update_post(
        &self,
        id: u64,
        update: &PostUpdate,
        auth: (&str, &str),
    ) -> Result<(), AsyncError> {
        if id == 0 {
            return Err(AsyncError::RequestRejected);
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
                return Err(AsyncError::RequestRejected);
            }
            params.push(("post[parent_id]", parent_id.to_string()));
        }
        if let Some(parent_id) = update.old_parent_id {
            if parent_id == 0 {
                return Err(AsyncError::RequestRejected);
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
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .patch(format!("{}/posts/{id}.json", self.destinations.base_url))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        ensure_not_rejected(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn comment(
        &self,
        id: u64,
        auth: Option<(&str, &str)>,
    ) -> Result<Comment, AsyncError> {
        if id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .get(format!("{}/comments/{id}.json", self.destinations.base_url));
        let response = self.send_checked(with_auth(request, auth)).await?;
        parse_json(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn update_comment(
        &self,
        id: u64,
        body: &str,
        auth: (&str, &str),
    ) -> Result<(), AsyncError> {
        if id == 0 || body.trim().is_empty() {
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .patch(format!("{}/comments/{id}.json", self.destinations.base_url))
            .form(&[("comment[body]", body.trim().to_string())]);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        ensure_not_rejected(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn hide_comment(&self, id: u64, auth: (&str, &str)) -> Result<Comment, AsyncError> {
        if id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let request = self.http.post(format!(
            "{}/comments/{id}/hide.json",
            self.destinations.base_url
        ));
        let body = self
            .send_checked(with_auth(request, Some(auth)))
            .await?
            .bytes()
            .await
            .map_err(map_reqwest_error)?;
        ensure_not_rejected(&body)?;
        parse_json(&body)
    }

    pub async fn delete_comment(&self, id: u64, auth: (&str, &str)) -> Result<(), AsyncError> {
        if id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .delete(format!("{}/comments/{id}.json", self.destinations.base_url));
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        ensure_not_rejected(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn vote_comment(
        &self,
        comment_id: u64,
        score: i8,
        no_unvote: bool,
        auth: (&str, &str),
    ) -> Result<CommentVoteResult, AsyncError> {
        if comment_id == 0 || !matches!(score, -1 | 1) {
            return Err(AsyncError::RequestRejected);
        }
        let request = self
            .http
            .post(format!(
                "{}/comments/{comment_id}/votes.json",
                self.destinations.base_url
            ))
            .query(&[
                ("score", score.to_string()),
                ("no_unvote", no_unvote.to_string()),
            ]);
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        parse_json(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn delete_comment_vote(
        &self,
        comment_id: u64,
        auth: (&str, &str),
    ) -> Result<(), AsyncError> {
        if comment_id == 0 {
            return Err(AsyncError::RequestRejected);
        }
        let request = self.http.delete(format!(
            "{}/comments/{comment_id}/votes.json",
            self.destinations.base_url
        ));
        let response = self.send_checked(with_auth(request, Some(auth))).await?;
        ensure_not_rejected(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    pub async fn user(
        &self,
        id_or_name: &str,
        auth: Option<(&str, &str)>,
    ) -> Result<User, AsyncError> {
        let value = id_or_name.trim();
        if value.is_empty() {
            return Err(AsyncError::RequestRejected);
        }
        let request = self.http.get(format!(
            "{}/users/{}.json",
            self.destinations.base_url,
            encode_path_segment(value)
        ));
        let response = self.send_checked(with_auth(request, auth)).await?;
        parse_json(&response.bytes().await.map_err(map_reqwest_error)?)
    }

    async fn get_list<T: DeserializeOwned>(
        &self,
        path: &str,
        params: &[(&'static str, String)],
        auth: Option<(&str, &str)>,
        envelope: &str,
    ) -> Result<Vec<T>, AsyncError> {
        let request = self
            .http
            .get(format!("{}{path}", self.destinations.base_url))
            .query(params);
        let response = self.send_checked(with_auth(request, auth)).await?;
        let body = response.bytes().await.map_err(map_reqwest_error)?;
        parse_list(body.as_ref(), envelope)
    }

    async fn send_raw(&self, request: RequestBuilder) -> Result<Response, AsyncError> {
        let mut request = request.build().map_err(map_reqwest_error)?;
        let origin = request.url().origin().ascii_serialization();
        if origin != self.destinations.origin {
            request.headers_mut().remove(AUTHORIZATION);
        }
        self.limiter.acquire(&origin).await;
        let response = self
            .http
            .execute(request)
            .await
            .map_err(map_reqwest_error)?;
        let status = response.status().as_u16();
        if matches!(status, 429 | 503) {
            if let Some(delay) = retry_after(&response) {
                self.limiter.on_retry_after(&origin, delay);
                return Err(AsyncError::RateLimited {
                    status,
                    retry_after: delay,
                });
            }
        }
        Ok(response)
    }

    async fn send_checked(&self, request: RequestBuilder) -> Result<Response, AsyncError> {
        let response = self.send_raw(request).await?;
        let status = response.status();
        if !status.is_success() {
            return Err(AsyncError::Status {
                status: status.as_u16(),
            });
        }
        Ok(response)
    }

    fn page_param(page: Page) -> Result<Option<String>, AsyncError> {
        Ok(match page {
            Page::First => None,
            Page::Number(number) => Some(number.max(1).to_string()),
            Page::Before(0) | Page::After(0) => return Err(AsyncError::RequestRejected),
            Page::Before(id) => Some(format!("b{id}")),
            Page::After(id) => Some(format!("a{id}")),
        })
    }

    fn rating_param(value: &str) -> Result<String, AsyncError> {
        let rating = value.trim().to_ascii_lowercase();
        if matches!(rating.as_str(), "s" | "q" | "e") {
            Ok(rating)
        } else {
            Err(AsyncError::RequestRejected)
        }
    }

    fn note_form(edit: &NoteEdit) -> Result<Vec<(String, String)>, AsyncError> {
        if edit.width == 0 || edit.height == 0 || edit.body.trim().is_empty() {
            return Err(AsyncError::RequestRejected);
        }
        Ok(vec![
            ("note[x]".into(), edit.x.to_string()),
            ("note[y]".into(), edit.y.to_string()),
            ("note[width]".into(), edit.width.to_string()),
            ("note[height]".into(), edit.height.to_string()),
            ("note[body]".into(), edit.body.trim().to_string()),
        ])
    }

    fn upload_fields(draft: &UploadDraft) -> Result<Vec<(&'static str, String)>, AsyncError> {
        if draft.tags.trim().is_empty() || draft.parent_id == Some(0) {
            return Err(AsyncError::RequestRejected);
        }
        let mut fields = vec![
            ("upload[tag_string]", draft.tags.trim().to_string()),
            ("upload[source]", draft.source.clone()),
            ("upload[rating]", Self::rating_param(&draft.rating)?),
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
        if let Some(locked_rating) = draft.locked_rating {
            fields.push(("upload[locked_rating]", locked_rating.to_string()));
        }
        if let Some(locked_tags) = &draft.locked_tags {
            fields.push(("upload[locked_tags]", locked_tags.clone()));
        }
        Ok(fields)
    }

    async fn upload_result(
        &self,
        req: RequestBuilder,
        auth: (&str, &str),
    ) -> Result<UploadResult, AsyncError> {
        let response = self.send_raw(with_auth(req, Some(auth))).await?;
        let status = response.status();
        if !status.is_success() && status.as_u16() != 412 {
            return Err(AsyncError::Status {
                status: status.as_u16(),
            });
        }
        let body = response.bytes().await.map_err(map_reqwest_error)?;
        if body.iter().all(|byte| byte.is_ascii_whitespace()) {
            return Err(AsyncError::Status {
                status: status.as_u16(),
            });
        }
        let result: UploadResult = parse_json(body.as_ref())?;
        if status.is_success() && result.success {
            return Ok(result);
        }
        if status.is_success() || status.as_u16() == 412 {
            return Err(AsyncError::UploadRejected {
                reason: result
                    .reason
                    .unwrap_or_else(|| format!("HTTP {}", status.as_u16())),
                location: result.location,
                post_id: result.post_id,
            });
        }
        Err(AsyncError::Status {
            status: status.as_u16(),
        })
    }
}

#[cfg(feature = "async")]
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

#[cfg(feature = "async")]
pub(crate) fn pool_query_params(
    query: &PoolQuery,
) -> Result<Vec<(&'static str, String)>, AsyncError> {
    let mut params: Vec<(&'static str, String)> = Vec::new();
    if let Some(value) = &query.name_matches {
        if !value.trim().is_empty() {
            params.push(("search[name_matches]", value.clone()));
        }
    }
    if let Some(ids) = &query.ids {
        if ids.is_empty() || ids.contains(&0) {
            return Err(AsyncError::RequestRejected);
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
            return Err(AsyncError::RequestRejected);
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
        params.push(("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()));
    }
    if let Some(page) = AsyncClient::page_param(query.page)? {
        params.push(("page", page));
    }
    Ok(params)
}

#[cfg(feature = "async")]
fn with_auth(request: RequestBuilder, auth: Option<(&str, &str)>) -> RequestBuilder {
    match auth {
        Some((username, api_key)) => request.basic_auth(username, Some(api_key)),
        None => request,
    }
}

#[cfg(feature = "async")]
fn retry_after(response: &Response) -> Option<Duration> {
    let value = response.headers().get(RETRY_AFTER)?.to_str().ok()?.trim();
    if value.bytes().all(|byte| byte.is_ascii_digit()) {
        return value.parse().ok().map(Duration::from_secs);
    }
    Some(
        httpdate::parse_http_date(value)
            .ok()?
            .duration_since(SystemTime::now())
            .unwrap_or(Duration::ZERO),
    )
}

#[cfg(feature = "async")]
fn map_reqwest_error(error: reqwest::Error) -> AsyncError {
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
    AsyncError::Http { kind }
}

fn map_json_error(error: serde_json::Error) -> AsyncError {
    use serde_json::error::Category;
    let kind = match error.classify() {
        Category::Io => "I/O error",
        Category::Syntax => "syntax error",
        Category::Data => "unexpected data shape",
        Category::Eof => "unexpected end of response",
    };
    AsyncError::Json { kind }
}

pub(crate) fn parse_json<T: DeserializeOwned>(bytes: &[u8]) -> Result<T, AsyncError> {
    serde_json::from_slice(bytes).map_err(map_json_error)
}

#[cfg(feature = "async")]
pub(crate) fn parse_list<T: DeserializeOwned>(
    bytes: &[u8],
    envelope: &str,
) -> Result<Vec<T>, AsyncError> {
    let value: serde_json::Value = parse_json(bytes)?;
    let list = match value {
        serde_json::Value::Array(_) => value,
        serde_json::Value::Object(mut object) => {
            object.remove(envelope).unwrap_or(serde_json::Value::Null)
        }
        _ => serde_json::Value::Null,
    };
    serde_json::from_value(list).map_err(map_json_error)
}

#[cfg(feature = "async")]
fn parse_post_list(bytes: &[u8], static_media_base: Option<&str>) -> Result<Vec<Post>, AsyncError> {
    let raw: Vec<RawPost> = parse_list(bytes, "posts")?;
    Ok(raw
        .into_iter()
        .map(|post| Post::from_raw(post, static_media_base))
        .collect())
}

#[cfg(feature = "async")]
pub(crate) fn parse_suggestions(body: &[u8]) -> Result<Vec<String>, AsyncError> {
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

#[cfg(feature = "async")]
pub(crate) fn check_identity(body: &[u8]) -> Result<(), AsyncError> {
    let me: IdentityResponse = parse_json(body)?;
    let is_anonymous = me.id.is_none()
        || me
            .name
            .as_deref()
            .map_or(false, |name| name.eq_ignore_ascii_case("anonymous"));
    if is_anonymous {
        Err(AsyncError::AuthenticationFailed)
    } else {
        Ok(())
    }
}

#[cfg(feature = "async")]
pub(crate) fn ensure_not_rejected(body: &[u8]) -> Result<(), AsyncError> {
    if body.iter().all(|byte| byte.is_ascii_whitespace()) {
        return Ok(());
    }
    let value: serde_json::Value = parse_json(body)?;
    if value.get("success").and_then(|v| v.as_bool()) == Some(false) {
        return Err(AsyncError::RequestRejected);
    }
    Ok(())
}

#[cfg(feature = "async")]
#[derive(Deserialize)]
#[serde(untagged)]
enum SuggestionsResponse {
    List(Vec<TagEntry>),
    Wrapped { tags: Vec<TagEntry> },
}

#[cfg(feature = "async")]
#[derive(Deserialize)]
struct TagEntry {
    #[serde(default)]
    name: Option<String>,
    #[serde(default, alias = "post_count")]
    count: Option<u64>,
}

#[cfg(feature = "async")]
#[derive(Deserialize)]
struct IdentityResponse {
    #[serde(default)]
    id: Option<u64>,
    #[serde(default)]
    name: Option<String>,
}
