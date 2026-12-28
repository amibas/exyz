use crate::{
    AccountSettings, AsyncClient, Auth, ClientConfig, Comment, CommentVoteResult, Error, Identity,
    Note, NoteEdit, NoteQuery, Pool, PoolDraft, PoolQuery, PoolUpdate, PopularScale, Post,
    PostFlag, PostFlagDraft, PostFlagQuery, PostPage, PostUpdate, Tag, TagQuery, TagRelation,
    TagRelationQuery, UploadDraft, UploadResult, User, VoteResult,
};
use std::collections::HashMap;
use std::future::Future;
use std::path::Path;
use std::sync::Arc;
use tokio::runtime::{Builder, Runtime};

/// Synchronous Blep API client backed by the native async client.
#[derive(Clone)]
pub struct Client {
    inner: AsyncClient,
    runtime: Arc<Runtime>,
}

trait LegacyBlockOn {
    fn block_on_legacy<T>(
        &self,
        future: impl Future<Output = Result<T, crate::AsyncError>>,
    ) -> Result<T, Error>;
}

impl LegacyBlockOn for Runtime {
    fn block_on_legacy<T>(
        &self,
        future: impl Future<Output = Result<T, crate::AsyncError>>,
    ) -> Result<T, Error> {
        self.block_on(future).map_err(Error::from)
    }
}

impl Client {
    pub fn new(user_agent: &str) -> Result<Self, Error> {
        Self::with_config(user_agent, ClientConfig::default())
    }

    pub fn with_base_url(user_agent: &str, base_url: &str) -> Result<Self, Error> {
        Self::with_config(user_agent, ClientConfig::new(base_url))
    }

    pub fn with_config(user_agent: &str, config: ClientConfig) -> Result<Self, Error> {
        let inner = AsyncClient::with_config(user_agent, config)?;
        let runtime = Builder::new_current_thread().enable_all().build()?;
        Ok(Self {
            inner,
            runtime: Arc::new(runtime),
        })
    }

    pub fn search(
        &self,
        tags: &str,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, Error> {
        self.runtime
            .block_on_legacy(self.inner.search(tags, page, limit, auth))
    }

    /// Search posts using a numbered page or a Blep post ID cursor.
    pub fn search_page(
        &self,
        tags: &str,
        page: PostPage,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, Error> {
        self.runtime
            .block_on_legacy(self.inner.search_page(tags, page, limit, auth))
    }

    pub fn post(&self, id: u64, auth: Option<Auth<'_>>) -> Result<Post, Error> {
        self.runtime.block_on_legacy(self.inner.post(id, auth))
    }

    pub fn popular(
        &self,
        date: &str,
        scale: PopularScale,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, Error> {
        self.runtime
            .block_on_legacy(self.inner.popular(date, scale, auth))
    }

    pub fn suggestions(&self, prefix: &str, limit: u32) -> Result<Vec<Tag>, Error> {
        self.runtime
            .block_on_legacy(self.inner.suggestions(prefix, limit))
    }

    pub fn tags(&self, query: &TagQuery, auth: Option<Auth<'_>>) -> Result<Vec<Tag>, Error> {
        self.runtime.block_on_legacy(self.inner.tags(query, auth))
    }

    pub fn tag_aliases(
        &self,
        query: &TagRelationQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<TagRelation>, Error> {
        self.runtime
            .block_on_legacy(self.inner.tag_aliases(query, auth))
    }

    pub fn tag_implications(
        &self,
        query: &TagRelationQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<TagRelation>, Error> {
        self.runtime
            .block_on_legacy(self.inner.tag_implications(query, auth))
    }

    pub fn comments(
        &self,
        post_id: u64,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Comment>, Error> {
        self.runtime
            .block_on_legacy(self.inner.comments(post_id, page, limit, auth))
    }

    pub fn create_comment(
        &self,
        post_id: u64,
        body: &str,
        auth: Auth<'_>,
    ) -> Result<Comment, Error> {
        self.runtime
            .block_on_legacy(self.inner.create_comment(post_id, body, auth))
    }

    pub fn comment(&self, id: u64, auth: Option<Auth<'_>>) -> Result<Comment, Error> {
        self.runtime.block_on_legacy(self.inner.comment(id, auth))
    }

    pub fn update_comment(&self, id: u64, body: &str, auth: Auth<'_>) -> Result<(), Error> {
        self.runtime
            .block_on_legacy(self.inner.update_comment(id, body, auth))
    }

    pub fn delete_comment(&self, id: u64, auth: Auth<'_>) -> Result<(), Error> {
        self.runtime
            .block_on_legacy(self.inner.delete_comment(id, auth))
    }

    pub fn vote_comment(
        &self,
        comment_id: u64,
        score: i8,
        no_unvote: bool,
        auth: Auth<'_>,
    ) -> Result<CommentVoteResult, Error> {
        self.runtime
            .block_on_legacy(self.inner.vote_comment(comment_id, score, no_unvote, auth))
    }

    pub fn delete_comment_vote(&self, comment_id: u64, auth: Auth<'_>) -> Result<(), Error> {
        self.runtime
            .block_on_legacy(self.inner.delete_comment_vote(comment_id, auth))
    }

    pub fn user(&self, id_or_name: &str, auth: Option<Auth<'_>>) -> Result<User, Error> {
        self.runtime
            .block_on_legacy(self.inner.user(id_or_name, auth))
    }

    /// Verify the authenticated account through the protected `/users/me.json` endpoint.
    pub fn verify(&self, auth: Auth<'_>) -> Result<Identity, Error> {
        self.runtime.block_on_legacy(self.inner.verify(auth))
    }

    /// Fetch the authenticated account's app-visible settings.
    pub fn settings(&self, auth: Auth<'_>) -> Result<AccountSettings, Error> {
        self.runtime.block_on_legacy(self.inner.settings(auth))
    }

    /// Update changed whitelisted preferences, then refetch from the server.
    pub fn update_settings(
        &self,
        id: u64,
        changes: &serde_json::Value,
        auth: Auth<'_>,
    ) -> Result<AccountSettings, Error> {
        self.runtime
            .block_on_legacy(self.inner.update_settings(id, changes, auth))
    }

    /// List a Blep user's favorites. With no user ID, Blep uses the authenticated account.
    pub fn favorites(
        &self,
        user_id: Option<u64>,
        page: u32,
        limit: u32,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<Post>, Error> {
        self.runtime
            .block_on_legacy(self.inner.favorites(user_id, page, limit, auth))
    }

    /// Look up public post totals for one batch of exact tag names.
    pub fn tag_counts(&self, names: &[String]) -> Result<HashMap<String, u64>, Error> {
        self.runtime.block_on_legacy(self.inner.tag_counts(names))
    }

    pub fn pool(&self, id: u64, auth: Option<Auth<'_>>) -> Result<Pool, Error> {
        self.runtime.block_on_legacy(self.inner.pool(id, auth))
    }

    pub fn set_favorite(&self, id: u64, enabled: bool, auth: Auth<'_>) -> Result<(), Error> {
        self.runtime
            .block_on_legacy(self.inner.set_favorite(id, enabled, auth))
    }

    pub fn notes(&self, query: &NoteQuery, auth: Option<Auth<'_>>) -> Result<Vec<Note>, Error> {
        self.runtime.block_on_legacy(self.inner.notes(query, auth))
    }

    pub fn create_note(
        &self,
        post_id: u64,
        edit: &NoteEdit,
        auth: Auth<'_>,
    ) -> Result<Note, Error> {
        self.runtime
            .block_on_legacy(self.inner.create_note(post_id, edit, auth))
    }

    pub fn update_note(&self, id: u64, edit: &NoteEdit, auth: Auth<'_>) -> Result<Note, Error> {
        self.runtime
            .block_on_legacy(self.inner.update_note(id, edit, auth))
    }

    pub fn delete_note(&self, id: u64, auth: Auth<'_>) -> Result<(), Error> {
        self.runtime
            .block_on_legacy(self.inner.delete_note(id, auth))
    }

    pub fn revert_note(&self, id: u64, version_id: u64, auth: Auth<'_>) -> Result<(), Error> {
        self.runtime
            .block_on_legacy(self.inner.revert_note(id, version_id, auth))
    }

    pub fn pools(&self, query: &PoolQuery, auth: Option<Auth<'_>>) -> Result<Vec<Pool>, Error> {
        self.runtime.block_on_legacy(self.inner.pools(query, auth))
    }

    pub fn create_pool(&self, draft: &PoolDraft, auth: Auth<'_>) -> Result<Pool, Error> {
        self.runtime
            .block_on_legacy(self.inner.create_pool(draft, auth))
    }

    pub fn update_pool(&self, id: u64, update: &PoolUpdate, auth: Auth<'_>) -> Result<Pool, Error> {
        self.runtime
            .block_on_legacy(self.inner.update_pool(id, update, auth))
    }

    pub fn revert_pool(&self, id: u64, version_id: u64, auth: Auth<'_>) -> Result<(), Error> {
        self.runtime
            .block_on_legacy(self.inner.revert_pool(id, version_id, auth))
    }

    pub fn vote(
        &self,
        post_id: u64,
        score: i8,
        no_unvote: bool,
        auth: Auth<'_>,
    ) -> Result<VoteResult, Error> {
        self.runtime
            .block_on_legacy(self.inner.vote(post_id, score, no_unvote, auth))
    }

    pub fn delete_vote(&self, post_id: u64, auth: Auth<'_>) -> Result<(), Error> {
        self.runtime
            .block_on_legacy(self.inner.delete_vote(post_id, auth))
    }

    /// Upload a post from a direct URL. Blep downloads the file from that URL.
    pub fn upload_from_url(
        &self,
        draft: &UploadDraft,
        direct_url: &str,
        auth: Auth<'_>,
    ) -> Result<UploadResult, Error> {
        self.runtime
            .block_on_legacy(self.inner.upload_from_url(draft, direct_url, auth))
    }

    /// Upload a local file as multipart form data.
    pub fn upload_file(
        &self,
        draft: &UploadDraft,
        path: &Path,
        auth: Auth<'_>,
    ) -> Result<UploadResult, Error> {
        self.runtime
            .block_on_legacy(self.inner.upload_file(draft, path, auth))
    }

    pub fn post_flags(
        &self,
        query: &PostFlagQuery,
        auth: Option<Auth<'_>>,
    ) -> Result<Vec<PostFlag>, Error> {
        self.runtime
            .block_on_legacy(self.inner.post_flags(query, auth))
    }

    pub fn create_post_flag(
        &self,
        draft: &PostFlagDraft,
        auth: Auth<'_>,
    ) -> Result<PostFlag, Error> {
        self.runtime
            .block_on_legacy(self.inner.create_post_flag(draft, auth))
    }

    pub fn update_post(&self, id: u64, update: &PostUpdate, auth: Auth<'_>) -> Result<(), Error> {
        self.runtime
            .block_on_legacy(self.inner.update_post(id, update, auth))
    }
}
