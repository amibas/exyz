use std::path::Path;
use std::sync::LazyLock;

use tokio::runtime::{Builder, Runtime};

use crate::{
    AccountSettings, AsyncClient, ClientConfig, Comment, CommentVoteResult, Error, Note, NoteEdit,
    NoteQuery, Page, Pool, PoolDraft, PoolQuery, PoolUpdate, PopularScale, Post, PostFlag,
    PostFlagDraft, PostFlagQuery, PostUpdate, Tag, TagQuery, TagRelation, TagRelationQuery,
    UploadDraft, UploadResult, User, VoteResult,
};

fn runtime() -> Result<&'static Runtime, Error> {
    static RUNTIME: LazyLock<Result<Runtime, std::io::Error>> =
        LazyLock::new(|| Builder::new_current_thread().enable_all().build());
    RUNTIME.as_ref().map_err(|_| Error::Http {
        kind: "runtime initialization failed",
    })
}

/// Synchronous client for the e621 API.
#[derive(Clone)]
pub struct Client(AsyncClient);

macro_rules! blocking_endpoints {
    ($( $(#[$doc:meta])* pub fn $name:ident(&self, $($arg:ident: $ty:ty),+ $(,)?) -> $output:ty; )+) => {
        impl Client {
            $(
                $(#[$doc])*
                pub fn $name(&self, $($arg: $ty),+) -> $output {
                    runtime()?.block_on(self.0.$name($($arg),+)).map_err(Error::from)
                }
            )+
        }
    };
}

impl Client {
    pub fn new(user_agent: &str) -> Result<Self, Error> {
        AsyncClient::new(user_agent).map(Self).map_err(Error::from)
    }

    pub fn with_base_url(user_agent: &str, base_url: &str) -> Result<Self, Error> {
        AsyncClient::with_base_url(user_agent, base_url)
            .map(Self)
            .map_err(Error::from)
    }

    pub fn with_config(user_agent: &str, config: ClientConfig) -> Result<Self, Error> {
        AsyncClient::with_config(user_agent, config)
            .map(Self)
            .map_err(Error::from)
    }
}

blocking_endpoints! {
    pub fn search(
        &self,
        tags: &str,
        page: u32,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, Error>;

    pub fn search_page(
        &self,
        tags: &str,
        page: Page,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, Error>;

    pub fn popular(
        &self,
        date: &str,
        scale: PopularScale,
        safe_only: bool,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, Error>;

    pub fn post(&self, id: u64, auth: Option<(&str, &str)>) -> Result<Post, Error>;

    pub fn pool(&self, id: u64, auth: Option<(&str, &str)>) -> Result<Pool, Error>;

    pub fn avatar_previews(
        &self,
        ids: &[u64],
        safe_only: bool,
    ) -> Result<std::collections::HashMap<u64, String>, Error>;

    pub fn comments(
        &self,
        post_id: u64,
        page: u32,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Comment>, Error>;

    pub fn create_comment(
        &self,
        post_id: u64,
        body: &str,
        auth: (&str, &str),
    ) -> Result<Comment, Error>;

    pub fn set_favorite(&self, id: u64, enabled: bool, auth: (&str, &str)) -> Result<(), Error>;

    pub fn tag_counts(
        &self,
        names: &[String],
    ) -> Result<std::collections::HashMap<String, u64>, Error>;

    pub fn suggestions(&self, prefix: &str) -> Result<Vec<String>, Error>;

    pub fn account_avatar(
        &self,
        auth: (&str, &str),
        safe_only: bool,
    ) -> Result<Option<String>, Error>;

    pub fn settings(&self, auth: (&str, &str)) -> Result<AccountSettings, Error>;

    pub fn update_settings(
        &self,
        id: u64,
        changes: &serde_json::Value,
        auth: (&str, &str),
    ) -> Result<AccountSettings, Error>;

    pub fn verify(&self, auth: (&str, &str)) -> Result<(), Error>;

    pub fn favorites(
        &self,
        user_id: Option<u64>,
        page: u32,
        limit: u32,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<Post>, Error>;

    pub fn tags(&self, query: &TagQuery, auth: Option<(&str, &str)>) -> Result<Vec<Tag>, Error>;

    pub fn tag_aliases(
        &self,
        query: &TagRelationQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<TagRelation>, Error>;

    pub fn tag_implications(
        &self,
        query: &TagRelationQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<TagRelation>, Error>;

    pub fn notes(&self, query: &NoteQuery, auth: Option<(&str, &str)>) -> Result<Vec<Note>, Error>;

    pub fn create_note(
        &self,
        post_id: u64,
        edit: &NoteEdit,
        auth: (&str, &str),
    ) -> Result<Note, Error>;

    pub fn update_note(&self, id: u64, edit: &NoteEdit, auth: (&str, &str)) -> Result<Note, Error>;

    pub fn delete_note(&self, id: u64, auth: (&str, &str)) -> Result<(), Error>;

    pub fn revert_note(&self, id: u64, version_id: u64, auth: (&str, &str)) -> Result<(), Error>;

    pub fn pools(&self, query: &PoolQuery, auth: Option<(&str, &str)>) -> Result<Vec<Pool>, Error>;

    pub fn create_pool(&self, draft: &PoolDraft, auth: (&str, &str)) -> Result<Pool, Error>;

    pub fn update_pool(
        &self,
        id: u64,
        update: &PoolUpdate,
        auth: (&str, &str),
    ) -> Result<Pool, Error>;

    pub fn revert_pool(&self, id: u64, version_id: u64, auth: (&str, &str)) -> Result<(), Error>;

    pub fn post_flags(
        &self,
        query: &PostFlagQuery,
        auth: Option<(&str, &str)>,
    ) -> Result<Vec<PostFlag>, Error>;

    pub fn create_post_flag(
        &self,
        draft: &PostFlagDraft,
        auth: (&str, &str),
    ) -> Result<PostFlag, Error>;

    pub fn vote(
        &self,
        post_id: u64,
        score: i8,
        no_unvote: bool,
        auth: (&str, &str),
    ) -> Result<VoteResult, Error>;

    pub fn delete_vote(&self, post_id: u64, auth: (&str, &str)) -> Result<(), Error>;

    pub fn upload_from_url(
        &self,
        draft: &UploadDraft,
        direct_url: &str,
        auth: (&str, &str),
    ) -> Result<UploadResult, Error>;

    pub fn upload_file(
        &self,
        draft: &UploadDraft,
        path: &Path,
        auth: (&str, &str),
    ) -> Result<UploadResult, Error>;

    pub fn update_post(
        &self,
        id: u64,
        update: &PostUpdate,
        auth: (&str, &str),
    ) -> Result<(), Error>;

    pub fn comment(&self, id: u64, auth: Option<(&str, &str)>) -> Result<Comment, Error>;

    pub fn update_comment(&self, id: u64, body: &str, auth: (&str, &str)) -> Result<(), Error>;

    pub fn delete_comment(&self, id: u64, auth: (&str, &str)) -> Result<(), Error>;

    pub fn vote_comment(
        &self,
        comment_id: u64,
        score: i8,
        no_unvote: bool,
        auth: (&str, &str),
    ) -> Result<CommentVoteResult, Error>;

    pub fn delete_comment_vote(&self, comment_id: u64, auth: (&str, &str)) -> Result<(), Error>;

    pub fn user(&self, id_or_name: &str, auth: Option<(&str, &str)>) -> Result<User, Error>;
}
