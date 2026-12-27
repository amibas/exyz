use blep_api::{
    AsyncClient, AsyncError, Auth, NoteQuery, PoolQuery, PopularScale, Post, PostPage, TagCategory,
    TagOrder, TagQuery,
};
use std::collections::{BTreeMap, HashMap};

use serde_json::Value;

use crate::adapter::{
    Auth as Credentials, SiteAdapter, SiteResult, COMMENT_LIMIT, NOTE_LIMIT, SUGGESTION_LIMIT,
};
use crate::wire::{
    BridgeError, ErrorCode, PoolCategory, PoolOrder, PoolSearch, Scale, WireAccountSettings,
    WireComment, WireIdentity, WireNote, WirePool, WirePost, WireVideoSource,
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
    ) -> SiteResult<Vec<WirePost>> {
        Ok(self
            .0
            .favorites(None, page, limit, Some(blep_auth(auth)))
            .await?
            .into_iter()
            .map(Into::into)
            .collect())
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

pub(crate) fn non_empty(value: Option<&str>) -> Option<&str> {
    value.filter(|text| !text.is_empty())
}

pub(crate) fn clamp_u32(value: u32) -> i32 {
    value.min(i32::MAX as u32) as i32
}

pub(crate) fn clamp_i64(value: i64) -> i32 {
    value.clamp(i32::MIN as i64, i32::MAX as i64) as i32
}

pub(crate) fn clamp_u64(value: u64) -> i32 {
    value.min(i32::MAX as u64) as i32
}

pub(crate) fn is_video_ext(ext: &str) -> bool {
    matches!(
        ext.to_ascii_lowercase().as_str(),
        "webm" | "mp4" | "mov" | "mkv" | "m4v"
    )
}

pub(crate) fn sample_height(key: &str) -> u64 {
    key.trim_end_matches(|c: char| !c.is_ascii_digit())
        .parse::<u64>()
        .ok()
        .unwrap_or(0)
}

pub(crate) fn sample_dimension(key: &str) -> Option<u32> {
    u32::try_from(sample_height(key)).ok()
}

fn media_url(media: Option<&blep_api::Media>) -> String {
    media
        .and_then(|media| {
            non_empty(media.url.as_deref()).or_else(|| non_empty(media.alt.as_deref()))
        })
        .unwrap_or("")
        .to_owned()
}

pub(crate) fn video_source(
    kind: &str,
    url: &str,
    width: Option<u32>,
    height: Option<u32>,
    codec: Option<&str>,
    size: Option<u64>,
) -> WireVideoSource {
    WireVideoSource {
        kind: kind.to_owned(),
        url: url.to_owned(),
        width: width.map(clamp_u32).unwrap_or(0),
        height: height.map(clamp_u32).unwrap_or(0),
        codec: codec.unwrap_or_default().to_owned(),
        size: size.unwrap_or(0),
    }
}

fn blep_video_url(original_url: &str, ext: &str, sample: Option<&blep_api::Media>) -> String {
    if let Some(alternates) = sample.and_then(|sample| sample.alternates.as_ref()) {
        if let Some(url) = alternates
            .variants
            .as_ref()
            .and_then(|variants| variants.get("mp4"))
            .and_then(|variant| variant.as_ref())
            .and_then(|variant| non_empty(variant.url.as_deref()))
        {
            return url.to_owned();
        }
        for key in ["720p", "480p"] {
            if let Some(url) = alternates
                .samples
                .as_ref()
                .and_then(|samples| samples.get(key))
                .and_then(|sample| sample.as_ref())
                .and_then(|sample| non_empty(sample.url.as_deref()))
            {
                return url.to_owned();
            }
        }
        if let Some(url) = alternates
            .original
            .as_ref()
            .and_then(|original| non_empty(original.url.as_deref()))
        {
            return url.to_owned();
        }
    }
    if is_video_ext(ext) && !original_url.is_empty() {
        return original_url.to_owned();
    }
    String::new()
}

fn blep_video_sources(
    file: Option<&blep_api::File>,
    sample: Option<&blep_api::Media>,
    original_url: &str,
    ext: &str,
) -> Vec<WireVideoSource> {
    let alternates = sample.and_then(|sample| sample.alternates.as_ref());
    let original_variant = alternates.and_then(|alternates| alternates.original.as_ref());
    let mut result = Vec::new();
    if is_video_ext(ext) || original_variant.is_some() {
        let url = original_variant
            .and_then(|variant| non_empty(variant.url.as_deref()))
            .map(str::to_owned)
            .or_else(|| non_empty(Some(original_url)).map(str::to_owned));
        if let Some(url) = url.as_deref() {
            let width = original_variant
                .and_then(|variant| variant.width)
                .or_else(|| file.map(|file| file.width));
            let height = original_variant
                .and_then(|variant| variant.height)
                .or_else(|| file.map(|file| file.height));
            let codec = original_variant
                .and_then(|variant| variant.codec.as_deref())
                .or_else(|| (!ext.is_empty()).then_some(ext));
            let size = original_variant
                .and_then(|variant| variant.size)
                .or_else(|| file.and_then(|file| file.size));
            result.push(video_source("original", url, width, height, codec, size));
        }
    }
    let Some(alternates) = alternates else {
        return result;
    };
    if let Some(variants) = &alternates.variants {
        for (kind, variant) in variants {
            let Some(variant) = variant.as_ref() else {
                continue;
            };
            let Some(url) = non_empty(variant.url.as_deref()) else {
                continue;
            };
            result.push(video_source(
                kind,
                url,
                variant.width,
                variant.height,
                variant.codec.as_deref(),
                variant.size,
            ));
        }
    }
    if let Some(samples) = &alternates.samples {
        let mut samples: Vec<_> = samples.iter().collect();
        samples.sort_by(|(a_key, a), (b_key, b)| {
            let a_height = a
                .as_ref()
                .and_then(|sample| sample.height)
                .map(u64::from)
                .unwrap_or_else(|| sample_height(a_key));
            let b_height = b
                .as_ref()
                .and_then(|sample| sample.height)
                .map(u64::from)
                .unwrap_or_else(|| sample_height(b_key));
            b_height.cmp(&a_height).then_with(|| a_key.cmp(b_key))
        });
        for (kind, sample) in samples {
            let Some(sample) = sample.as_ref() else {
                continue;
            };
            let Some(url) = non_empty(sample.url.as_deref()) else {
                continue;
            };
            result.push(video_source(
                kind,
                url,
                sample.width.or_else(|| sample_dimension(kind)),
                sample.height.or_else(|| sample_dimension(kind)),
                sample.codec.as_deref(),
                sample.size,
            ));
        }
    }
    result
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
        let video = blep_video_url(&original_url, ext, sample.as_ref());
        let video_sources = blep_video_sources(file.as_ref(), sample.as_ref(), &original_url, ext);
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
