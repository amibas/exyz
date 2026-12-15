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
pub struct Post {
    pub id: u64,
    pub uploader_id: u64,
    pub uploader_name: String,
    pub preview: String,
    pub sample: String,
    pub original: String,
    pub video: String,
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
        } = raw;

        let artists = artist_list(tags.as_ref());
        let (tags, tag_groups) = grouped_tags(tags.unwrap_or_default());
        let original = files.as_ref().and_then(|f| f.original.as_ref());
        let width = dimension(original.and_then(|o| o.width));
        let height = dimension(original.and_then(|o| o.height));

        Post {
            id,
            uploader_id: uploader_id.unwrap_or_default(),
            uploader_name: uploader_name.unwrap_or_default(),
            preview: image_url(files.as_ref().and_then(|f| f.preview.as_ref())),
            sample: image_url(files.as_ref().and_then(|f| f.sample.as_ref())),
            original: original
                .and_then(|o| non_empty(o.url.as_deref()))
                .unwrap_or("")
                .to_owned(),
            video: video_url(files.as_ref()),
            ext: files
                .as_ref()
                .and_then(|f| f.meta.as_ref())
                .and_then(|m| m.ext.as_deref())
                .unwrap_or("")
                .to_owned(),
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

fn video_url(files: Option<&RawFiles>) -> String {
    let files = match files {
        Some(files) => files,
        None => return String::new(),
    };
    let ext = files
        .meta
        .as_ref()
        .and_then(|m| m.ext.as_deref())
        .unwrap_or("");
    let original = files
        .original
        .as_ref()
        .and_then(|o| non_empty(o.url.as_deref()));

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
}

#[derive(Deserialize)]
struct RawOriginal {
    #[serde(default)]
    url: Option<String>,
    #[serde(default)]
    width: Option<u64>,
    #[serde(default)]
    height: Option<u64>,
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
