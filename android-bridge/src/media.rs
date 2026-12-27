use crate::wire::WireVideoSource;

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

#[derive(Default)]
pub(crate) struct Rendition<'a> {
    pub url: Option<&'a str>,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub codec: Option<&'a str>,
    pub size: Option<u64>,
}

impl Rendition<'_> {
    fn source(self, kind: &str) -> Option<WireVideoSource> {
        Some(WireVideoSource {
            url: non_empty(self.url)?.to_owned(),
            kind: kind.to_owned(),
            width: self.width.map(clamp_u32).unwrap_or(0),
            height: self.height.map(clamp_u32).unwrap_or(0),
            codec: self.codec.unwrap_or_default().to_owned(),
            size: self.size.unwrap_or(0),
        })
    }
}

pub(crate) fn video_media<'a>(
    file: Rendition<'a>,
    original: Option<Rendition<'a>>,
    variants: impl Iterator<Item = (&'a str, Rendition<'a>)>,
    samples: impl Iterator<Item = (&'a str, Rendition<'a>)>,
) -> (String, Vec<WireVideoSource>) {
    let mut sources = Vec::new();
    if original.is_some()
        || matches!(
            file.codec.unwrap_or_default().to_ascii_lowercase().as_str(),
            "webm" | "mp4" | "mov" | "mkv" | "m4v"
        )
    {
        let original = original.unwrap_or_default();
        sources.extend(
            Rendition {
                url: non_empty(original.url).or(file.url),
                width: original.width.or(file.width),
                height: original.height.or(file.height),
                codec: original.codec.or(file.codec),
                size: original.size.or(file.size),
            }
            .source("original"),
        );
    }
    sources.extend(variants.filter_map(|(kind, variant)| variant.source(kind)));
    let sample_start = sources.len();
    sources.extend(samples.filter_map(|(kind, mut sample)| {
        if sample.height.is_none() {
            sample.height = kind.strip_suffix('p').and_then(|h| h.parse().ok());
        }
        sample.source(kind)
    }));
    sources[sample_start..]
        .sort_unstable_by(|a, b| b.height.cmp(&a.height).then_with(|| a.kind.cmp(&b.kind)));
    let preferred = ["mp4", "720p", "480p", "original"]
        .into_iter()
        .find_map(|kind| sources.iter().find(|source| source.kind == kind))
        .map(|source| source.url.clone())
        .unwrap_or_default();
    (preferred, sources)
}
