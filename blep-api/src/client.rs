use crate::model::{Posts, Single};
use crate::{Comment, PopularScale, Post, PostPage, Tag};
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
        let req = match page {
            PostPage::First => req,
            PostPage::Number(number) => req.query(&[("page", number.max(1))]),
            PostPage::Before(0) | PostPage::After(0) => return Err(Error::Invalid),
            PostPage::Before(id) => req.query(&[("page", format!("b{id}"))]),
            PostPage::After(id) => req.query(&[("page", format!("a{id}"))]),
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
        if body.trim().is_empty() {
            return Err(Error::Invalid);
        }
        let req = self.http.post(format!("{SITE}/comments.json")).form(&[
            ("comment[post_id]", post_id.to_string().as_str()),
            ("comment[body]", body.trim()),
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
        Ok(())
    }
}
