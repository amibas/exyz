use crate::model::{
    Comment, Note, NoteEdit, NoteQuery, Pool, PoolDraft, PoolQuery, PoolUpdate, PopularScale, Post,
    PostPage, PostUpdate, Posts, Single, Tag, TagOrder, TagQuery, TagRelation, TagRelationQuery,
    VoteResult,
};
use reqwest::blocking::{Client as Http, RequestBuilder};
use serde::de::DeserializeOwned;
use std::sync::Mutex;
use std::time::{Duration, Instant};

const SITE: &str = "https://blep.art";
static NEXT: Mutex<Option<Instant>> = Mutex::new(None);

#[derive(thiserror::Error, Debug)]
pub enum Error {
    #[error("invalid Blep request parameters")]
    Invalid,
    #[error("Blep returned HTTP {0}")]
    Status(u16),
    #[error("Blep rejected the operation")]
    Rejected,
    #[error("invalid Blep response")]
    Decode(#[from] serde_json::Error),
    #[error("Blep connection failed")]
    Network(#[source] reqwest::Error),
}

fn network(e: reqwest::Error) -> Error {
    Error::Network(e.without_url())
}

#[derive(Clone, Copy)]
pub struct Auth<'a> {
    pub username: &'a str,
    pub api_key: &'a str,
}

#[derive(Clone)]
pub struct Client {
    http: Http,
}

impl Client {
    pub fn new(user_agent: &str) -> Result<Self, Error> {
        if user_agent.trim().is_empty() {
            return Err(Error::Invalid);
        }
        let http = Http::builder()
            .user_agent(user_agent)
            .redirect(reqwest::redirect::Policy::none())
            .timeout(Duration::from_secs(30))
            .connect_timeout(Duration::from_secs(10))
            .build()
            .map_err(network)?;
        Ok(Self { http })
    }

    fn send(
        &self,
        mut req: RequestBuilder,
        auth: Option<Auth<'_>>,
    ) -> Result<reqwest::blocking::Response, Error> {
        if let Some(auth) = auth {
            if auth.username.trim().is_empty() || auth.api_key.trim().is_empty() {
                return Err(Error::Invalid);
            }
            req = req.basic_auth(auth.username, Some(auth.api_key));
        }
        {
            let mut next = NEXT.lock().unwrap_or_else(|err| err.into_inner());
            if let Some(time) = *next {
                std::thread::sleep(time.saturating_duration_since(Instant::now()));
            }
            *next = Some(Instant::now() + Duration::from_secs(1));
        }
        let response = req.send().map_err(network)?;
        if !response.status().is_success() {
            return Err(Error::Status(response.status().as_u16()));
        }
        Ok(response)
    }

    fn json<T: DeserializeOwned>(
        &self,
        req: RequestBuilder,
        auth: Option<Auth<'_>>,
    ) -> Result<T, Error> {
        Ok(serde_json::from_slice(
            &self.send(req, auth)?.bytes().map_err(network)?,
        )?)
    }

    fn list<T: DeserializeOwned>(
        &self,
        req: RequestBuilder,
        auth: Option<Auth<'_>>,
        envelope: &str,
    ) -> Result<Vec<T>, Error> {
        let value: serde_json::Value = self.json(req, auth)?;
        let list = match value {
            serde_json::Value::Array(_) => value,
            serde_json::Value::Object(mut object) => {
                object.remove(envelope).unwrap_or(serde_json::Value::Null)
            }
            _ => serde_json::Value::Null,
        };
        Ok(serde_json::from_value(list)?)
    }

    fn expect_ok(&self, req: RequestBuilder, auth: Option<Auth<'_>>) -> Result<(), Error> {
        let body = self.send(req, auth)?.bytes().map_err(network)?;
        if body.is_empty() {
            return Ok(());
        }
        let value: serde_json::Value = serde_json::from_slice(&body)?;
        if value.get("success").and_then(serde_json::Value::as_bool) == Some(false) {
            return Err(Error::Rejected);
        }
        Ok(())
    }

    fn page_param(page: PostPage) -> Result<Option<String>, Error> {
        Ok(match page {
            PostPage::First => None,
            PostPage::Number(number) => Some(number.max(1).to_string()),
            PostPage::Before(0) | PostPage::After(0) => return Err(Error::Invalid),
            PostPage::Before(id) => Some(format!("b{id}")),
            PostPage::After(id) => Some(format!("a{id}")),
        })
    }

    fn add_page(
        mut params: Vec<(&'static str, String)>,
        page: PostPage,
    ) -> Result<Vec<(&'static str, String)>, Error> {
        if let Some(value) = Self::page_param(page)? {
            params.push(("page", value));
        }
        Ok(params)
    }

    fn validate_note_edit(edit: &NoteEdit) -> Result<(), Error> {
        if edit.width == 0 || edit.height == 0 || edit.body.trim().is_empty() {
            return Err(Error::Invalid);
        }
        Ok(())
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

    pub fn search(
        &self,
        tags: &str,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, Error> {
        self.search_page(tags, PostPage::Number(page), limit, auth)
    }

    /// Search posts using a numbered page or a Blep post ID cursor.
    pub fn search_page(
        &self,
        tags: &str,
        page: PostPage,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, Error> {
        let req = self
            .http
            .get(format!("{SITE}/posts.json"))
            .query(&[("tags", tags)])
            .query(&[("limit", limit.clamp(1, 320))]);
        let req = match Self::page_param(page)? {
            Some(page) => req.query(&[("page", page)]),
            None => req,
        };
        Ok(self.json::<Posts>(req, auth)?.posts)
    }

    pub fn post(&self, id: u64, auth: Option<Auth<'_>>) -> Result<Post, Error> {
        Ok(self
            .json::<Single>(self.http.get(format!("{SITE}/posts/{id}.json")), auth)?
            .post)
    }

    pub fn popular(
        &self,
        date: &str,
        scale: PopularScale,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, Error> {
        let req = self
            .http
            .get(format!("{SITE}/popular.json"))
            .query(&[("date", date)])
            .query(&[("scale", scale)]);
        Ok(self.json::<Posts>(req, auth)?.posts)
    }

    pub fn suggestions(&self, prefix: &str, limit: u32) -> Result<Vec<Tag>, Error> {
        let name = format!("{prefix}*");
        let req = self
            .http
            .get(format!("{SITE}/tags.json"))
            .query(&[
                ("search[name_matches]", name.as_str()),
                ("search[order]", "count"),
            ])
            .query(&[("limit", limit.clamp(1, 100))]);
        self.json(req, None)
    }

    pub fn comments(
        &self,
        post_id: u64,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Comment>, Error> {
        let req = self
            .http
            .get(format!("{SITE}/comments.json"))
            .query(&[("group_by", "comment")])
            .query(&[("search[post_id]", post_id)])
            .query(&[("page", page.max(1)), ("limit", limit.clamp(1, 100))]);
        self.json(req, auth)
    }

    pub fn create_comment(
        &self,
        post_id: u64,
        body: &str,
        auth: Auth<'_>,
    ) -> Result<Comment, Error> {
        if post_id == 0 || body.trim().is_empty() {
            return Err(Error::Invalid);
        }
        let req = self.http.post(format!("{SITE}/comments.json")).form(&[
            ("comment[post_id]", post_id.to_string()),
            ("comment[body]", body.trim().to_string()),
        ]);
        self.json(req, Some(auth))
    }

    /// List a Blep user's favorites. With no user ID, Blep uses the authenticated account.
    pub fn favorites(
        &self,
        user_id: Option<u64>,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, Error> {
        if user_id == Some(0) || (user_id.is_none() && auth.is_none()) {
            return Err(Error::Invalid);
        }
        let req = self
            .http
            .get(format!("{SITE}/favorites.json"))
            .query(&[("page", page.max(1)), ("limit", limit.clamp(1, 320))]);
        let req = match user_id {
            Some(id) => req.query(&[("user_id", id)]),
            None => req,
        };
        Ok(self.json::<Posts>(req, auth)?.posts)
    }

    pub fn set_favorite(&self, id: u64, enabled: bool, auth: Auth<'_>) -> Result<(), Error> {
        if id == 0 {
            return Err(Error::Invalid);
        }
        let req = if enabled {
            self.http
                .post(format!("{SITE}/favorites.json"))
                .form(&[("post_id", id)])
        } else {
            self.http.delete(format!("{SITE}/favorites/{id}.json"))
        };
        let body = self.send(req, Some(auth))?.bytes().map_err(network)?;
        if !body.is_empty()
            && serde_json::from_slice::<serde_json::Value>(&body)?["success"] == false
        {
            return Err(Error::Rejected);
        }
        if let Some(post_id) = query.post_id {
            if post_id == 0 {
                return Err(Error::Invalid);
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
                return Err(Error::Invalid);
            }
            params.push(("search[creator_id]", creator_id.to_string()));
        }
        if let Some(is_active) = query.is_active {
            params.push(("search[is_active]", is_active.to_string()));
        }
        if let Some(limit) = query.limit {
            params.push(("limit", limit.clamp(1, 320).to_string()));
        }
        let req = self.http.get(format!("{SITE}/notes.json")).query(&params);
        self.list(req, auth, "notes")
    }
}
