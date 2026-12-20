use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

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

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct VideoSource {
    pub kind: String,
    pub url: String,
    pub width: i32,
    pub height: i32,
    pub codec: String,
    pub size: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Post {
    pub id: u64,
    pub uploader_id: u64,
    pub uploader_name: String,
    pub preview: String,
    pub sample: String,
    pub original: String,
    pub video: String,
    pub video_sources: Vec<VideoSource>,
    pub ext: String,
    pub width: i32,
    pub height: i32,
    pub score: i32,
    pub favorites: i32,
    pub rating: String,
    pub artists: Vec<String>,
    pub tags: Vec<String>,
    /// Consecutive (category, count) spans in `tags`, without duplicating tag strings.
    pub tag_groups: Vec<(String, usize)>,
    pub description: String,
    pub favorited: bool,
    pub pool_ids: Vec<u64>,
    pub parent_id: Option<u64>,
    pub child_ids: Vec<u64>,
    pub has_notes: bool,
}

impl Post {
    pub(crate) fn from_raw(raw: RawPost) -> Post {
        let RawPost {
            id,
            uploader_id,
            uploader_name,
            files,
            tags,
            description,
            rating,
            stats,
            is_favorited,
            pools,
            relationships,
            has,
            has_notes,
        } = raw;
        let relationships = relationships.unwrap_or_default();

        let artists = artist_list(tags.as_ref());
        let (tags, tag_groups) = grouped_tags(tags.unwrap_or_default());
        let meta = files.as_ref().and_then(|f| f.meta.as_ref());
        let original = files.as_ref().and_then(|f| f.original.as_ref());
        let width = dimension(original.and_then(|o| o.width));
        let height = dimension(original.and_then(|o| o.height));
        let ext = meta.and_then(|m| m.ext.as_deref()).unwrap_or("");
        let preview_direct = image_url(files.as_ref().and_then(|f| f.preview.as_ref()));
        let preview = if preview_direct.is_empty() {
            static_media_url(meta, Some("preview"), "jpg").unwrap_or_default()
        } else {
            preview_direct
        };
        let sample_direct = image_url(files.as_ref().and_then(|f| f.sample.as_ref()));
        let has_sample = meta.and_then(|m| m.has_sample).unwrap_or(false);
        let sample = if !sample_direct.is_empty() {
            sample_direct
        } else if has_sample {
            static_media_url(meta, Some("sample"), "jpg").unwrap_or_default()
        } else {
            String::new()
        };
        let original_url = original
            .and_then(|o| non_empty(o.url.as_deref()))
            .map(str::to_owned)
            .or_else(|| static_media_url(meta, None, ext))
            .unwrap_or_default();

        Post {
            id,
            uploader_id: uploader_id.unwrap_or_default(),
            uploader_name: uploader_name.unwrap_or_default(),
            preview,
            sample,
            original: original_url,
            video: video_url(files.as_ref()),
            video_sources: video_sources(files.as_ref()),
            ext: ext.to_owned(),
            width,
            height,
            score: clamp_i32(
                stats
                    .as_ref()
                    .and_then(|s| s.score.as_ref())
                    .and_then(|s| s.total)
                    .unwrap_or(0),
            ),
            favorites: clamp_i32(stats.as_ref().and_then(|s| s.fav_count).unwrap_or(0)),
            rating: rating.unwrap_or_default(),
            artists,
            tags,
            tag_groups,
            description: description.unwrap_or_default(),
            pool_ids: pools.unwrap_or_default(),
            parent_id: relationships.parent_id,
            child_ids: relationships.children.unwrap_or_default(),
            has_notes: has
                .and_then(|value| value.notes)
                .or(has_notes)
                .unwrap_or(false),
            favorited: stats
                .as_ref()
                .and_then(|s| s.is_favorited)
                .or(is_favorited)
                .unwrap_or(false),
        }
    }
}

fn non_empty(value: Option<&str>) -> Option<&str> {
    value.filter(|text| !text.is_empty())
}

fn image_url(image: Option<&RawImages>) -> String {
    image
        .and_then(|img| non_empty(img.jpg.as_deref()).or_else(|| non_empty(img.webp.as_deref())))
        .unwrap_or("")
        .to_owned()
}

fn static_media_url(meta: Option<&RawMeta>, folder: Option<&str>, ext: &str) -> Option<String> {
    let md5 = meta
        .and_then(|m| m.md5.as_deref())
        .filter(|md5| md5.len() >= 4 && md5.is_ascii());
    let md5 = md5?;
    if ext.is_empty() {
        return None;
    }
    let folder = folder
        .filter(|folder| !folder.is_empty())
        .map(|folder| format!("{folder}/"))
        .unwrap_or_default();
    Some(format!(
        "https://static1.e621.net/data/{folder}{}/{}/{md5}.{ext}",
        &md5[..2],
        &md5[2..4],
    ))
}

fn video_url(files: Option<&RawFiles>) -> String {
    let files = match files {
        Some(files) => files,
        None => return String::new(),
    };
    let meta = files.meta.as_ref();
    let ext = meta.and_then(|m| m.ext.as_deref()).unwrap_or("");
    let original_url = files
        .original
        .as_ref()
        .and_then(|o| non_empty(o.url.as_deref()))
        .map(str::to_owned)
        .or_else(|| static_media_url(meta, None, ext));
    let original = original_url.as_deref();

    if let Some(video) = files.video.as_ref() {
        if let Some(url) = video
            .variants
            .as_ref()
            .and_then(|variants| variants.get("mp4"))
            .and_then(|variant| variant.as_ref())
            .and_then(|variant| non_empty(variant.url.as_deref()))
        {
            return url.to_owned();
        }
        for key in ["720p", "480p"] {
            if let Some(url) = video
                .samples
                .as_ref()
                .and_then(|samples| samples.get(key))
                .and_then(|variant| variant.as_ref())
                .and_then(|variant| non_empty(variant.url.as_deref()))
            {
                return url.to_owned();
            }
        }
        if let Some(url) = video
            .original
            .as_ref()
            .and_then(|o| non_empty(o.url.as_deref()))
        {
            return url.to_owned();
        }
    }

    if is_video_ext(ext) {
        if let Some(url) = original {
            return url.to_owned();
        }
    }
    String::new()
}

fn is_video_ext(ext: &str) -> bool {
    matches!(
        ext.to_ascii_lowercase().as_str(),
        "webm" | "mp4" | "mov" | "mkv" | "m4v"
    )
}

fn video_source(
    kind: &str,
    url: &str,
    width: Option<u64>,
    height: Option<u64>,
    codec: Option<&str>,
    size: Option<u64>,
) -> VideoSource {
    VideoSource {
        kind: kind.to_owned(),
        url: url.to_owned(),
        width: dimension(width),
        height: dimension(height),
        codec: codec.unwrap_or_default().to_owned(),
        size: size.unwrap_or(0),
    }
}

fn sample_height(key: &str) -> u64 {
    key.trim_end_matches(|c: char| !c.is_ascii_digit())
        .parse::<u64>()
        .ok()
        .unwrap_or(0)
}

fn video_sources(files: Option<&RawFiles>) -> Vec<VideoSource> {
    let Some(files) = files else {
        return Vec::new();
    };
    let meta_ext = files
        .meta
        .as_ref()
        .and_then(|m| m.ext.as_deref())
        .unwrap_or("");
    let is_video = is_video_ext(meta_ext);
    let video = files.video.as_ref();
    let original_variant = video.and_then(|v| v.original.as_ref());
    let original_file = files.original.as_ref();
    let mut result = Vec::new();

    let original_url = original_variant
        .and_then(|v| non_empty(v.url.as_deref()))
        .map(str::to_owned)
        .or_else(|| {
            if is_video {
                original_file
                    .and_then(|o| non_empty(o.url.as_deref()))
                    .map(str::to_owned)
                    .or_else(|| static_media_url(files.meta.as_ref(), None, meta_ext))
            } else {
                None
            }
        });
    if let Some(url) = original_url.as_deref() {
        let width = original_variant
            .and_then(|v| v.width)
            .or_else(|| original_file.and_then(|o| o.width));
        let height = original_variant
            .and_then(|v| v.height)
            .or_else(|| original_file.and_then(|o| o.height));
        let codec = original_variant
            .and_then(|v| v.codec.as_deref())
            .or_else(|| (!meta_ext.is_empty()).then_some(meta_ext));
        let size = original_variant
            .and_then(|v| v.size)
            .or_else(|| original_file.and_then(|o| o.size));
        result.push(video_source("original", url, width, height, codec, size));
    }

    if let Some(video) = video {
        if let Some(variants) = &video.variants {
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
        if let Some(samples) = &video.samples {
            let mut samples: Vec<_> = samples.iter().collect();
            samples.sort_by(|(a_key, a), (b_key, b)| {
                let a_height = a
                    .as_ref()
                    .and_then(|v| v.height)
                    .unwrap_or_else(|| sample_height(a_key));
                let b_height = b
                    .as_ref()
                    .and_then(|v| v.height)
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
                    sample.width.or_else(|| Some(sample_height(kind))),
                    sample.height.or_else(|| Some(sample_height(kind))),
                    sample.codec.as_deref(),
                    sample.size,
                ));
            }
        }
    }
    result
}

fn dimension(value: Option<u64>) -> i32 {
    match value {
        Some(value) if value > i32::MAX as u64 => i32::MAX,
        Some(value) => value as i32,
        None => 0,
    }
}

fn clamp_i32(value: i64) -> i32 {
    value.clamp(i32::MIN as i64, i32::MAX as i64) as i32
}

fn artist_list(tags: Option<&BTreeMap<String, Option<Vec<String>>>>) -> Vec<String> {
    tags.and_then(|tags| tags.get("artist"))
        .and_then(|list| list.as_ref())
        .map(|list| list.iter().filter(|tag| !tag.is_empty()).cloned().collect())
        .unwrap_or_default()
}

fn grouped_tags(
    mut tags: BTreeMap<String, Option<Vec<String>>>,
) -> (Vec<String>, Vec<(String, usize)>) {
    let mut result = Vec::new();
    let mut groups = Vec::new();
    let mut append = |category, list: Option<Vec<String>>| {
        let start = result.len();
        result.extend(list.into_iter().flatten().filter(|tag| !tag.is_empty()));
        if result.len() > start {
            groups.push((category, result.len() - start));
        }
    };
    for key in TAG_ORDER {
        if let Some((category, list)) = tags.remove_entry(key) {
            append(category, list);
        }
    }
    for (category, list) in tags {
        append(category, list);
    }
    (result, groups)
}

#[derive(Deserialize)]
pub(crate) struct RawPost {
    id: u64,
    uploader_id: Option<u64>,
    uploader_name: Option<String>,
    #[serde(default)]
    files: Option<RawFiles>,
    #[serde(default)]
    tags: Option<BTreeMap<String, Option<Vec<String>>>>,
    #[serde(default)]
    description: Option<String>,
    #[serde(default)]
    rating: Option<String>,
    #[serde(default)]
    stats: Option<RawStats>,
    #[serde(default)]
    is_favorited: Option<bool>,
    pools: Option<Vec<u64>>,
    relationships: Option<Relationships>,
    #[serde(default)]
    has: Option<RawHas>,
    #[serde(default)]
    has_notes: Option<bool>,
}

#[derive(Default, Deserialize)]
struct RawHas {
    #[serde(default)]
    notes: Option<bool>,
}

#[derive(Default, Deserialize)]
struct Relationships {
    parent_id: Option<u64>,
    children: Option<Vec<u64>>,
}

#[derive(Deserialize)]
struct RawFiles {
    #[serde(default)]
    meta: Option<RawMeta>,
    #[serde(default)]
    original: Option<RawOriginal>,
    #[serde(default)]
    preview: Option<RawImages>,
    #[serde(default)]
    sample: Option<RawImages>,
    #[serde(default)]
    video: Option<RawVideo>,
}

#[derive(Deserialize)]
struct RawMeta {
    #[serde(default)]
    ext: Option<String>,
    #[serde(default)]
    md5: Option<String>,
    #[serde(default)]
    has_sample: Option<bool>,
}

#[derive(Deserialize)]
struct RawOriginal {
    #[serde(default)]
    url: Option<String>,
    #[serde(default)]
    width: Option<u64>,
    #[serde(default)]
    height: Option<u64>,
    #[serde(default)]
    size: Option<u64>,
}

#[derive(Deserialize)]
struct RawImages {
    #[serde(default)]
    jpg: Option<String>,
    #[serde(default)]
    webp: Option<String>,
}

#[derive(Deserialize)]
struct RawVideo {
    #[serde(default)]
    variants: Option<BTreeMap<String, Option<RawVideoVariant>>>,
    #[serde(default)]
    samples: Option<BTreeMap<String, Option<RawVideoVariant>>>,
    #[serde(default)]
    original: Option<RawVideoVariant>,
}

#[derive(Deserialize)]
struct RawVideoVariant {
    #[serde(default)]
    url: Option<String>,
    #[serde(default)]
    width: Option<u64>,
    #[serde(default)]
    height: Option<u64>,
    #[serde(default)]
    codec: Option<String>,
    #[serde(default)]
    size: Option<u64>,
}

#[derive(Deserialize)]
struct RawStats {
    #[serde(default)]
    score: Option<RawScore>,
    #[serde(default)]
    fav_count: Option<i64>,
    #[serde(default)]
    is_favorited: Option<bool>,
}

#[derive(Deserialize)]
struct RawScore {
    #[serde(default)]
    total: Option<i64>,
}
