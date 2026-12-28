use blep_api::{
    AsyncClient, AsyncError, Auth, NoteQuery, PoolQuery, PopularScale, Post, PostPage, TagCategory,
    TagOrder, TagQuery,
};
use std::collections::{BTreeMap, HashMap};

use serde_json::Value;

use crate::adapter::{
    Auth as Credentials, SiteAdapter, SiteResult, COMMENT_LIMIT, NOTE_LIMIT, SUGGESTION_LIMIT,
};
use crate::media::{clamp_i64, clamp_u32, clamp_u64, non_empty, video_media, Rendition};
use crate::wire::{
    BridgeError, ErrorCode, PoolCategory, PoolOrder, PoolSearch, Scale, WireAccountSettings,
    WireComment, WireFavorites, WireIdentity, WireNote, WirePool, WirePost, WireUserProfile,
    WireVote,
};

pub(crate) struct BlepAdapter(pub AsyncClient);

impl SiteAdapter for BlepAdapter {
    async fn search(
        &self,
        tags: &str,
        page: u32,
        limit: u32,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WirePost>> {
        Ok(self
            .0
            .search(tags, page, limit, auth.map(blep_auth))
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn popular(
        &self,
        scale: Scale,
        date: &str,
        safe_only: bool,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WirePost>> {
        let scale = match scale {
            Scale::Day => PopularScale::Day,
            Scale::Week => PopularScale::Week,
            Scale::Month => PopularScale::Month,
        };
        Ok(self
            .0
            .popular(date, scale, auth.map(blep_auth))
            .await?
            .into_iter()
            .filter(|post| !safe_only || post.rating == "s")
            .map(Into::into)
            .collect())
    }

    async fn tag_counts(&self, tags: &[String]) -> SiteResult<HashMap<String, u64>> {
        Ok(self.0.tag_counts(tags).await?)
    }

    async fn post(&self, id: u64, auth: Option<Credentials<'_>>) -> SiteResult<WirePost> {
        Ok(self.0.post(id, auth.map(blep_auth)).await?.into())
    }

    async fn post_vote(
        &self,
        id: u64,
        direction: i8,
        auth: Credentials<'_>,
    ) -> SiteResult<WireVote> {
        let result = self.0.vote(id, direction, true, blep_auth(auth)).await?;
        Ok(WireVote {
            score: clamp_i64(result.score),
            direction: result.our_score,
        })
    }

    async fn delete_post_vote(&self, id: u64, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self.0.delete_vote(id, blep_auth(auth)).await?)
    }

    async fn notes(
        &self,
        post_id: u64,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WireNote>> {
        let query = NoteQuery {
            post_id: Some(post_id),
            is_active: Some(true),
            limit: Some(NOTE_LIMIT),
            ..Default::default()
        };
        Ok(self
            .0
            .notes(&query, auth.map(blep_auth))
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn pools(
        &self,
        query: PoolSearch,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WirePool>> {
        let query = PoolQuery {
            name_matches: query.name_matches,
            description_matches: query.description_matches,
            category: query.category.map(|category| match category {
                PoolCategory::Series => blep_api::PoolCategory::Series,
                PoolCategory::Collection => blep_api::PoolCategory::Collection,
            }),
            order: query.order.map(|order| match order {
                PoolOrder::Name => blep_api::PoolOrder::Name,
                PoolOrder::CreatedAt => blep_api::PoolOrder::CreatedAt,
                PoolOrder::UpdatedAt => blep_api::PoolOrder::UpdatedAt,
                PoolOrder::PostCount => blep_api::PoolOrder::PostCount,
            }),
            page: PostPage::Number(query.page),
            limit: Some(query.limit),
            ..Default::default()
        };
        Ok(self
            .0
            .pools(&query, auth.map(blep_auth))
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn pool(&self, id: u64, auth: Option<Credentials<'_>>) -> SiteResult<WirePool> {
        Ok(self.0.pool(id, auth.map(blep_auth)).await?.into())
    }

    async fn user_profile(
        &self,
        id: u64,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<WireUserProfile> {
        let user = self.0.user(&id.to_string(), auth.map(blep_auth)).await?;
        Ok(WireUserProfile {
            id: user.id,
            name: user.name,
            created_at: user.created_at,
            is_banned: user.is_banned,
            avatar_id: None,
            profile_about: user.profile_about.unwrap_or_default(),
            profile_artinfo: user.profile_artinfo.unwrap_or_default(),
            post_upload_count: user.post_upload_count,
            comment_count: user.comment_count,
            favorite_count: user.favorite_count,
        })
    }

    async fn comments(
        &self,
        post_id: u64,
        page: u32,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<WireComment>> {
        Ok(self
            .0
            .comments(post_id, page, COMMENT_LIMIT, auth.map(blep_auth))
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    async fn comment(&self, id: u64, auth: Option<Credentials<'_>>) -> SiteResult<WireComment> {
        Ok(self.0.comment(id, auth.map(blep_auth)).await?.into())
    }

    async fn hide_comment(&self, id: u64, auth: Credentials<'_>) -> SiteResult<WireComment> {
        Ok(self.0.hide_comment(id, blep_auth(auth)).await?.into())
    }

    async fn comment_vote(
        &self,
        id: u64,
        direction: i8,
        auth: Credentials<'_>,
    ) -> SiteResult<WireVote> {
        let result = self
            .0
            .vote_comment(id, direction, true, blep_auth(auth))
            .await?;
        Ok(WireVote {
            score: crate::media::clamp_i64(result.score),
            direction: result.our_score,
        })
    }

    async fn delete_comment_vote(&self, id: u64, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self.0.delete_comment_vote(id, blep_auth(auth)).await?)
    }

    async fn update_comment(&self, id: u64, body: &str, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self.0.update_comment(id, body, blep_auth(auth)).await?)
    }

    async fn create_comment(
        &self,
        post_id: u64,
        body: &str,
        auth: Credentials<'_>,
    ) -> SiteResult<WireComment> {
        Ok(self
            .0
            .create_comment(post_id, body, blep_auth(auth))
            .await?
            .into())
    }

    async fn suggestions(&self, prefix: &str) -> SiteResult<Vec<String>> {
        Ok(self
            .0
            .suggestions(prefix, SUGGESTION_LIMIT)
            .await?
            .into_iter()
            .map(|tag| tag.name)
            .collect())
    }

    async fn artist_suggestions(
        &self,
        prefix: &str,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<Vec<String>> {
        let query = TagQuery {
            name_matches: Some(format!("{prefix}*")),
            category: Some(TagCategory::Artist),
            order: Some(TagOrder::Count),
            hide_empty: Some(true),
            limit: Some(SUGGESTION_LIMIT),
            ..Default::default()
        };
        Ok(self
            .0
            .tags(&query, auth.map(blep_auth))
            .await?
            .into_iter()
            .map(|tag| tag.name)
            .collect())
    }

    async fn settings(&self, auth: Credentials<'_>) -> SiteResult<WireAccountSettings> {
        Ok(self.0.settings(blep_auth(auth)).await?.into())
    }

    async fn save_settings(
        &self,
        id: u64,
        changes: Value,
        auth: Credentials<'_>,
    ) -> SiteResult<WireAccountSettings> {
        Ok(self
            .0
            .update_settings(id, &changes, blep_auth(auth))
            .await?
            .into())
    }

    async fn verify(&self, auth: Credentials<'_>) -> SiteResult<WireIdentity> {
        let account = self.0.verify(blep_auth(auth)).await?;
        Ok(WireIdentity {
            id: account.id,
            name: account.name,
        })
    }

    async fn favorites(
        &self,
        page: u32,
        limit: u32,
        _safe_only: bool,
        auth: Credentials<'_>,
    ) -> SiteResult<WireFavorites> {
        let posts = self
            .0
            .favorites(None, page, limit, Some(blep_auth(auth)))
            .await?;
        Ok(WireFavorites::new(
            posts.into_iter().map(Into::into).collect(),
        ))
    }

    async fn public_favorites(
        &self,
        owner_id: u64,
        page: u32,
        limit: u32,
        auth: Option<Credentials<'_>>,
    ) -> SiteResult<WireFavorites> {
        let posts = self
            .0
            .favorites(Some(owner_id), page, limit, auth.map(blep_auth))
            .await?;
        Ok(WireFavorites::new(
            posts.into_iter().map(Into::into).collect(),
        ))
    }

    async fn set_favorite(&self, id: u64, enabled: bool, auth: Credentials<'_>) -> SiteResult<()> {
        Ok(self.0.set_favorite(id, enabled, blep_auth(auth)).await?)
    }
}

impl From<AsyncError> for BridgeError {
    fn from(error: AsyncError) -> Self {
        if let Some(status) = error.status() {
            return Self::http(status, error.retry_after());
        }
        match error {
            AsyncError::Invalid | AsyncError::Rejected => ErrorCode::BadRequest,
            AsyncError::Decode(_) => ErrorCode::Decode,
            _ => ErrorCode::Network,
        }
        .into()
    }
}

impl From<blep_api::Pool> for WirePool {
    fn from(value: blep_api::Pool) -> Self {
        Self {
            id: value.id,
            name: value.name,
            description: value.description,
            category: value.category,
            is_active: value.is_active,
            post_count: value.post_count,
            post_ids: value.post_ids,
            created_at: value.created_at,
            updated_at: value.updated_at,
            creator_name: value.creator_name,
            creator_id: value.creator_id,
        }
    }
}

impl From<blep_api::Note> for WireNote {
    fn from(value: blep_api::Note) -> Self {
        Self {
            id: value.id,
            post_id: value.post_id,
            x: value.x,
            y: value.y,
            width: value.width,
            height: value.height,
            is_active: value.is_active,
            body: value.body,
            creator_name: value.creator_name,
            creator_id: value.creator_id,
            created_at: value.created_at,
            updated_at: value.updated_at,
            version: value.version,
        }
    }
}

impl From<blep_api::AccountSettings> for WireAccountSettings {
    fn from(value: blep_api::AccountSettings) -> Self {
        Self {
            id: value.id,
            name: value.name,
            avatar_id: value.avatar_id,
            profile_about: value.profile_about,
            profile_artinfo: value.profile_artinfo,
            blacklisted_tags: value.blacklisted_tags,
            blacklist_users: value.blacklist_users,
            enable_safe_mode: value.enable_safe_mode,
            comment_threshold: value.comment_threshold,
            hide_comments: value.hide_comments,
            description_collapsed_initially: value.description_collapsed_initially,
            show_post_statistics: value.show_post_statistics,
        }
    }
}

fn blep_auth((username, api_key): Credentials<'_>) -> Auth<'_> {
    Auth { username, api_key }
}

const TAG_ORDER: [&str; 9] = [
    "general",
    "artist",
    "contributor",
    "copyright",
    "character",
    "species",
    "invalid",
    "meta",
    "lore",
];

fn media_url(media: Option<&blep_api::Media>) -> String {
    media
        .and_then(|media| {
            non_empty(media.url.as_deref()).or_else(|| non_empty(media.alt.as_deref()))
        })
        .unwrap_or("")
        .to_owned()
}

fn rendition(value: &blep_api::VideoRendition) -> Rendition<'_> {
    Rendition {
        url: value.url.as_deref(),
        width: value.width,
        height: value.height,
        codec: value.codec.as_deref(),
        size: value.size,
    }
}

fn renditions(
    map: Option<&BTreeMap<String, Option<blep_api::VideoRendition>>>,
) -> impl Iterator<Item = (&str, Rendition<'_>)> {
    map.into_iter()
        .flatten()
        .filter_map(|(key, item)| Some((key.as_str(), rendition(item.as_ref()?))))
}

fn flatten_tags(tags: BTreeMap<String, Vec<String>>) -> (Vec<String>, Vec<(String, usize)>) {
    let mut tags = tags;
    let mut result = Vec::new();
    let mut groups = Vec::new();
    let mut append = |category: String, list: Vec<String>| {
        let start = result.len();
        result.extend(list.into_iter().filter(|tag| !tag.is_empty()));
        if result.len() > start {
            groups.push((category, result.len() - start));
        }
    };
    for key in TAG_ORDER {
        if let Some(list) = tags.remove(key) {
            append(key.to_owned(), list);
        }
    }
    for (category, list) in tags {
        append(category, list);
    }
    (result, groups)
}

impl From<Post> for WirePost {
    fn from(post: Post) -> Self {
        let Post {
            id,
            file,
            preview,
            sample,
            tags,
            score,
            vote,
            fav_count,
            rating,
            pools,
            relationships,
            uploader_id,
            uploader_name,
            description,
            is_favorited,
            has_notes,
            ..
        } = post;
        let ext = file
            .as_ref()
            .map(|file| file.ext.as_str())
            .unwrap_or_default();
        let original_url = file
            .as_ref()
            .and_then(|file| non_empty(file.url.as_deref()))
            .unwrap_or_default()
            .to_owned();
        let preview_url = media_url(preview.as_ref());
        let sample_url = match sample.as_ref() {
            Some(sample) if sample.has != Some(false) => non_empty(sample.url.as_deref())
                .or_else(|| non_empty(sample.alt.as_deref()))
                .unwrap_or("")
                .to_owned(),
            _ => String::new(),
        };
        let alternates = sample.as_ref().and_then(|media| media.alternates.as_ref());
        let (video, video_sources) = video_media(
            Rendition {
                url: Some(&original_url),
                width: file.as_ref().map(|file| file.width),
                height: file.as_ref().map(|file| file.height),
                codec: non_empty(Some(ext)),
                size: file.as_ref().and_then(|file| file.size),
            },
            alternates.and_then(|a| a.original.as_ref()).map(rendition),
            renditions(alternates.and_then(|a| a.variants.as_ref())),
            renditions(alternates.and_then(|a| a.samples.as_ref())),
        );
        let artists = tags
            .get("artist")
            .map(|list| list.iter().filter(|tag| !tag.is_empty()).cloned().collect())
            .unwrap_or_default();
        let (tags, tag_groups) = flatten_tags(tags);
        WirePost {
            id,
            uploader_id: uploader_id.unwrap_or_default(),
            uploader_name: uploader_name.unwrap_or_default(),
            preview: preview_url,
            sample: sample_url,
            original: original_url,
            video,
            video_sources,
            ext: ext.to_owned(),
            width: file.as_ref().map(|file| clamp_u32(file.width)).unwrap_or(0),
            height: file
                .as_ref()
                .map(|file| clamp_u32(file.height))
                .unwrap_or(0),
            score: clamp_i64(score.total),
            vote,
            favorites: clamp_u64(fav_count),
            rating,
            artists,
            tags,
            tag_groups,
            description: description.unwrap_or_default(),
            favorited: is_favorited,
            pool_ids: pools,
            parent_id: relationships.parent_id,
            child_ids: relationships.children,
            has_notes,
        }
    }
}

impl From<blep_api::Comment> for WireComment {
    fn from(comment: blep_api::Comment) -> Self {
        WireComment {
            id: comment.id,
            post_id: comment.post_id,
            creator_id: comment.creator_id,
            creator_name: comment.creator_name,
            created_at: comment.created_at,
            score: clamp_i64(comment.score),
            is_hidden: comment.is_hidden,
            body: comment.body.unwrap_or_default(),
            updated_at: comment.updated_at,
            updater_id: comment.updater_id,
            updater_name: comment.updater_name,
            do_not_bump_post: comment.do_not_bump_post,
            is_sticky: comment.is_sticky,
            warning_type: comment.warning_type,
            warning_user_id: comment.warning_user_id,
            vote: comment.vote,
        }
    }
}
