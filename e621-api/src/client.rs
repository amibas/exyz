use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use reqwest::blocking::multipart::Form;
use reqwest::blocking::{Client as HttpClient, RequestBuilder, Response};
use reqwest::header::{HeaderMap, HeaderValue, USER_AGENT};
use reqwest::redirect::Policy;
use serde::de::DeserializeOwned;
use serde::Deserialize;

use crate::error::Error;
use crate::limiter::RateLimiter;
use crate::post::{Post, RawPost};
use crate::resources::{
    CommentVoteResult, Note, NoteEdit, NoteQuery, Page, PoolDraft, PoolQuery, PoolUpdate, PostFlag,
    PostFlagDraft, PostFlagQuery, PostUpdate, Tag, TagQuery, TagRelation, TagRelationQuery,
    UploadDraft, UploadResult, User, VoteResult,
};
use crate::settings::{parse_account_settings, patch_form, AccountSettings};
use crate::Comment;

const API_BASE: &str = "https://e621.net";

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
        self.search_page(tags, Page::Number(page), limit, auth)
    }

    pub fn search_page(
        &self,
        tags: &str,
        page: Page,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, Error> {
        let mut request = self
            .http
            .get(format!("{API_BASE}/posts.json"))
            .query(&[("tags", tags)])
            .query(&[
                ("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()),
                ("mode", "extended".into()),
                ("v2", "true".into()),
            ]);
        if let Some(page) = Self::page_param(page)? {
            request = request.query(&[("page", page)]);
        }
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
        parse_post_list(body.as_ref(), "posts")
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

    pub fn favorites(
        &self,
        user_id: Option<u64>,
        page: u32,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, Error> {
        if user_id == Some(0) || (user_id.is_none() && auth.is_none()) {
            return Err(Error::RequestRejected);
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
            .get(format!("{API_BASE}/favorites.json"))
            .query(&params);
        let response = self.send_checked(with_auth(request, auth))?;
        let body = response.bytes().map_err(map_reqwest_error)?;
        parse_post_list(body.as_ref(), "posts")
    }

    pub fn tags(&self, query: &TagQuery, auth: Option<(&str, &str)>) -> Result<Vec<Tag>, Error> {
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
        self.get_list("/tags.json", &params, auth, "tags")
    }

    pub fn tag_aliases(
        &self,
        query: &TagRelationQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<TagRelation>, Error> {
        self.tag_relations("/tag_aliases.json", query, auth, "tag_aliases")
    }

    pub fn tag_implications(
        &self,
        query: &TagRelationQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<TagRelation>, Error> {
        self.tag_relations("/tag_implications.json", query, auth, "tag_implications")
    }

    fn tag_relations(
        &self,
        path: &str,
        query: &TagRelationQuery,
        auth: Option<(&str, &str)>,
        envelope: &str,
    ) -> Result<Vec<TagRelation>, Error> {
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
                return Err(Error::RequestRejected);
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
                return Err(Error::RequestRejected);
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
        self.get_list(path, &params, auth, envelope)
    }

    pub fn notes(&self, query: &NoteQuery, auth: Option<(&str, &str)>) -> Result<Vec<Note>, Error> {
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(value) = &query.body_matches {
            if !value.trim().is_empty() {
                params.push(("search[body_matches]", value.clone()));
            }
        }
        if let Some(post_id) = query.post_id {
            if post_id == 0 {
                return Err(Error::RequestRejected);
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
                return Err(Error::RequestRejected);
            }
            params.push(("search[creator_id]", creator_id.to_string()));
        }
        if let Some(is_active) = query.is_active {
            params.push(("search[is_active]", is_active.to_string()));
        }
        if let Some(limit) = query.limit {
            params.push(("limit", limit.clamp(1, MAX_SEARCH_LIMIT).to_string()));
        }
        self.get_list("/notes.json", &params, auth, "notes")
    }

    pub fn create_note(
        &self,
        post_id: u64,
        edit: &NoteEdit,
        auth: (&str, &str),
    ) -> Result<Note, Error> {
        if post_id == 0 {
            return Err(Error::RequestRejected);
        }
        let mut params = Self::note_form(edit)?;
        params.push(("note[post_id]".into(), post_id.to_string()));
        let request = self
            .http
            .post(format!("{API_BASE}/notes.json"))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        parse_json(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn update_note(&self, id: u64, edit: &NoteEdit, auth: (&str, &str)) -> Result<Note, Error> {
        if id == 0 {
            return Err(Error::RequestRejected);
        }
        let params = Self::note_form(edit)?;
        let request = self
            .http
            .put(format!("{API_BASE}/notes/{id}.json"))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        parse_json(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn delete_note(&self, id: u64, auth: (&str, &str)) -> Result<(), Error> {
        if id == 0 {
            return Err(Error::RequestRejected);
        }
        let request = self.http.delete(format!("{API_BASE}/notes/{id}.json"));
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        ensure_not_rejected(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn revert_note(&self, id: u64, version_id: u64, auth: (&str, &str)) -> Result<(), Error> {
        if id == 0 || version_id == 0 {
            return Err(Error::RequestRejected);
        }
        let request = self
            .http
            .put(format!("{API_BASE}/notes/{id}/revert.json"))
            .form(&[("version_id", version_id.to_string())]);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        ensure_not_rejected(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn pools(&self, query: &PoolQuery, auth: Option<(&str, &str)>) -> Result<Vec<Pool>, Error> {
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(value) = &query.name_matches {
            if !value.trim().is_empty() {
                params.push(("search[name_matches]", value.clone()));
            }
        }
        if let Some(ids) = &query.ids {
            if ids.is_empty() || ids.contains(&0) {
                return Err(Error::RequestRejected);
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
                return Err(Error::RequestRejected);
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
        if let Some(page) = Self::page_param(query.page)? {
            params.push(("page", page));
        }
        self.get_list("/pools.json", &params, auth, "pools")
    }

    pub fn create_pool(&self, draft: &PoolDraft, auth: (&str, &str)) -> Result<Pool, Error> {
        let name = draft.name.trim();
        if name.is_empty() {
            return Err(Error::RequestRejected);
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
            .post(format!("{API_BASE}/pools.json"))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        parse_json(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn update_pool(
        &self,
        id: u64,
        update: &PoolUpdate,
        auth: (&str, &str),
    ) -> Result<Pool, Error> {
        if id == 0 {
            return Err(Error::RequestRejected);
        }
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(name) = &update.name {
            let name = name.trim();
            if name.is_empty() {
                return Err(Error::RequestRejected);
            }
            params.push(("pool[name]", name.to_string()));
        }
        if let Some(description) = &update.description {
            params.push(("pool[description]", description.clone()));
        }
        if let Some(post_ids) = &update.post_ids {
            if post_ids.contains(&0) {
                return Err(Error::RequestRejected);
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
            return Err(Error::RequestRejected);
        }
        let request = self
            .http
            .put(format!("{API_BASE}/pools/{id}.json"))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        parse_json(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn revert_pool(&self, id: u64, version_id: u64, auth: (&str, &str)) -> Result<(), Error> {
        if id == 0 || version_id == 0 {
            return Err(Error::RequestRejected);
        }
        let request = self
            .http
            .put(format!("{API_BASE}/pools/{id}/revert.json"))
            .form(&[("version_id", version_id.to_string())]);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        ensure_not_rejected(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn post_flags(
        &self,
        query: &PostFlagQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<PostFlag>, Error> {
        let mut params: Vec<(&'static str, String)> = Vec::new();
        if let Some(post_id) = query.post_id {
            if post_id == 0 {
                return Err(Error::RequestRejected);
            }
            params.push(("search[post_id]", post_id.to_string()));
        }
        if let Some(creator_id) = query.creator_id {
            if creator_id == 0 {
                return Err(Error::RequestRejected);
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
    }

    pub fn create_post_flag(
        &self,
        draft: &PostFlagDraft,
        auth: (&str, &str),
    ) -> Result<PostFlag, Error> {
        if draft.post_id == 0 || draft.reason_name.trim().is_empty() || draft.parent_id == Some(0) {
            return Err(Error::RequestRejected);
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
            .post(format!("{API_BASE}/post_flags.json"))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        parse_json(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn vote(
        &self,
        post_id: u64,
        score: i8,
        no_unvote: bool,
        auth: (&str, &str),
    ) -> Result<VoteResult, Error> {
        if post_id == 0 || !matches!(score, -1 | 1) {
            return Err(Error::RequestRejected);
        }
        let request = self
            .http
            .post(format!("{API_BASE}/posts/{post_id}/votes.json"))
            .query(&[
                ("score", score.to_string()),
                ("no_unvote", no_unvote.to_string()),
            ]);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        parse_json(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn delete_vote(&self, post_id: u64, auth: (&str, &str)) -> Result<(), Error> {
        if post_id == 0 {
            return Err(Error::RequestRejected);
        }
        let request = self
            .http
            .delete(format!("{API_BASE}/posts/{post_id}/votes.json"));
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        ensure_not_rejected(&response.bytes().map_err(map_reqwest_error)?)
    }

    /// Upload a post from a direct URL. e621 downloads the file from that URL.
    pub fn upload_from_url(
        &self,
        draft: &UploadDraft,
        direct_url: &str,
        auth: (&str, &str),
    ) -> Result<UploadResult, Error> {
        let direct_url = direct_url.trim();
        if direct_url.is_empty() {
            return Err(Error::RequestRejected);
        }
        let mut fields = Self::upload_fields(draft)?;
        fields.push(("upload[direct_url]", direct_url.to_string()));
        let request = self
            .http
            .post(format!("{API_BASE}/uploads.json"))
            .form(&fields);
        self.upload_result(request, auth)
    }

    /// Upload a local file as multipart form data.
    pub fn upload_file(
        &self,
        draft: &UploadDraft,
        path: &Path,
        auth: (&str, &str),
    ) -> Result<UploadResult, Error> {
        let fields = Self::upload_fields(draft)?;
        let mut form = Form::new();
        for (name, value) in fields {
            form = form.text(name, value);
        }
        form = form.file("upload[file]", path)?;
        let request = self
            .http
            .post(format!("{API_BASE}/uploads.json"))
            .multipart(form);
        self.upload_result(request, auth)
    }

    pub fn update_post(
        &self,
        id: u64,
        update: &PostUpdate,
        auth: (&str, &str),
    ) -> Result<(), Error> {
        if id == 0 {
            return Err(Error::RequestRejected);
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
                return Err(Error::RequestRejected);
            }
            params.push(("post[parent_id]", parent_id.to_string()));
        }
        if let Some(parent_id) = update.old_parent_id {
            if parent_id == 0 {
                return Err(Error::RequestRejected);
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
            return Err(Error::RequestRejected);
        }
        let request = self
            .http
            .patch(format!("{API_BASE}/posts/{id}.json"))
            .form(&params);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        ensure_not_rejected(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn comment(&self, id: u64, auth: Option<(&str, &str)>) -> Result<Comment, Error> {
        if id == 0 {
            return Err(Error::RequestRejected);
        }
        let request = self.http.get(format!("{API_BASE}/comments/{id}.json"));
        let response = self.send_checked(with_auth(request, auth))?;
        parse_json(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn update_comment(&self, id: u64, body: &str, auth: (&str, &str)) -> Result<(), Error> {
        if id == 0 || body.trim().is_empty() {
            return Err(Error::RequestRejected);
        }
        let request = self
            .http
            .patch(format!("{API_BASE}/comments/{id}.json"))
            .form(&[("comment[body]", body.trim().to_string())]);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        ensure_not_rejected(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn delete_comment(&self, id: u64, auth: (&str, &str)) -> Result<(), Error> {
        if id == 0 {
            return Err(Error::RequestRejected);
        }
        let request = self.http.delete(format!("{API_BASE}/comments/{id}.json"));
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        ensure_not_rejected(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn vote_comment(
        &self,
        comment_id: u64,
        score: i8,
        no_unvote: bool,
        auth: (&str, &str),
    ) -> Result<CommentVoteResult, Error> {
        if comment_id == 0 || !matches!(score, -1 | 1) {
            return Err(Error::RequestRejected);
        }
        let request = self
            .http
            .post(format!("{API_BASE}/comments/{comment_id}/votes.json"))
            .query(&[
                ("score", score.to_string()),
                ("no_unvote", no_unvote.to_string()),
            ]);
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        parse_json(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn delete_comment_vote(&self, comment_id: u64, auth: (&str, &str)) -> Result<(), Error> {
        if comment_id == 0 {
            return Err(Error::RequestRejected);
        }
        let request = self
            .http
            .delete(format!("{API_BASE}/comments/{comment_id}/votes.json"));
        let response = self.send_checked(with_auth(request, Some(auth)))?;
        ensure_not_rejected(&response.bytes().map_err(map_reqwest_error)?)
    }

    pub fn user(&self, id_or_name: &str, auth: Option<(&str, &str)>) -> Result<User, Error> {
        let value = id_or_name.trim();
        if value.is_empty() {
            return Err(Error::RequestRejected);
        }
        let request = self.http.get(format!(
            "{API_BASE}/users/{}.json",
            encode_path_segment(value)
        ));
        let response = self.send_checked(with_auth(request, auth))?;
        parse_json(&response.bytes().map_err(map_reqwest_error)?)
    }

    fn get_list<T: DeserializeOwned>(
        &self,
        path: &str,
        params: &[(&'static str, String)],
        auth: Option<(&str, &str)>,
        envelope: &str,
    ) -> Result<Vec<T>, Error> {
        let request = self.http.get(format!("{API_BASE}{path}")).query(params);
        let response = self.send_checked(with_auth(request, auth))?;
        let body = response.bytes().map_err(map_reqwest_error)?;
        parse_list(body.as_ref(), envelope)
    }

    fn send_raw(&self, request: RequestBuilder) -> Result<Response, Error> {
        self.limiter.acquire();
        request.send().map_err(map_reqwest_error)
    }

    fn send_checked(&self, request: RequestBuilder) -> Result<Response, Error> {
        let response = self.send_raw(request)?;
        let status = response.status();
        if !status.is_success() {
            return Err(Error::Status {
                status: status.as_u16(),
            });
        }
        Ok(response)
    }

    fn page_param(page: Page) -> Result<Option<String>, Error> {
        Ok(match page {
            Page::First => None,
            Page::Number(number) => Some(number.max(1).to_string()),
            Page::Before(0) | Page::After(0) => return Err(Error::RequestRejected),
            Page::Before(id) => Some(format!("b{id}")),
            Page::After(id) => Some(format!("a{id}")),
        })
    }

    fn rating_param(value: &str) -> Result<String, Error> {
        let rating = value.trim().to_ascii_lowercase();
        if matches!(rating.as_str(), "s" | "q" | "e") {
            Ok(rating)
        } else {
            Err(Error::RequestRejected)
        }
    }

    fn note_form(edit: &NoteEdit) -> Result<Vec<(String, String)>, Error> {
        if edit.width == 0 || edit.height == 0 || edit.body.trim().is_empty() {
            return Err(Error::RequestRejected);
        }
        Ok(vec![
            ("note[x]".into(), edit.x.to_string()),
            ("note[y]".into(), edit.y.to_string()),
            ("note[width]".into(), edit.width.to_string()),
            ("note[height]".into(), edit.height.to_string()),
            ("note[body]".into(), edit.body.trim().to_string()),
        ])
    }

    fn upload_fields(draft: &UploadDraft) -> Result<Vec<(&'static str, String)>, Error> {
        if draft.tags.trim().is_empty() || draft.parent_id == Some(0) {
            return Err(Error::RequestRejected);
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

    fn upload_result(
        &self,
        req: RequestBuilder,
        auth: (&str, &str),
    ) -> Result<UploadResult, Error> {
        let response = self.send_raw(with_auth(req, Some(auth)))?;
        let status = response.status();
        if !status.is_success() && status.as_u16() != 412 {
            return Err(Error::Status {
                status: status.as_u16(),
            });
        }
        let body = response.bytes().map_err(map_reqwest_error)?;
        if body.iter().all(|byte| byte.is_ascii_whitespace()) {
            return Err(Error::Status {
                status: status.as_u16(),
            });
        }
        let result: UploadResult = parse_json(body.as_ref())?;
        if status.is_success() && result.success {
            return Ok(result);
        }
        if status.is_success() || status.as_u16() == 412 {
            return Err(Error::UploadRejected {
                reason: result
                    .reason
                    .unwrap_or_else(|| format!("HTTP {}", status.as_u16())),
                location: result.location,
                post_id: result.post_id,
            });
        }
        Err(Error::Status {
            status: status.as_u16(),
        })
    }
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

pub(crate) fn parse_list<T: DeserializeOwned>(
    bytes: &[u8],
    envelope: &str,
) -> Result<Vec<T>, Error> {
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

fn parse_post_list(bytes: &[u8], envelope: &str) -> Result<Vec<Post>, Error> {
    let raw: Vec<RawPost> = parse_list(bytes, envelope)?;
    Ok(raw.into_iter().map(Post::from_raw).collect())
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
