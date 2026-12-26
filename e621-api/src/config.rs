use std::sync::Arc;

use reqwest::Url;

use crate::{AsyncRateLimiter, AsyncError};

const API_BASE: &str = "https://e621.net";
const SAFE_ORIGIN: &str = "https://e926.net";
pub(crate) const STATIC_MEDIA_BASE: &str = "https://static1.e621.net/data";

/// API destinations and optional request pacing for one Site.
#[derive(Clone)]
pub struct ClientConfig {
    /// Base URL for the Site's API, optionally including a path prefix.
    pub base_url: String,
    /// Alternate base URL used for safe popular when provided.
    pub safe_origin: Option<String>,
    /// Base URL for media links derived from post metadata when direct URLs are absent.
    pub static_media_base: Option<String>,
    /// Request pacing hook. `None` uses the client's one-request-per-second limiter.
    pub limiter: Option<Arc<dyn AsyncRateLimiter>>,
}

impl ClientConfig {
    /// Configure a Site with no separate safe or static media destination.
    pub fn new(base_url: impl Into<String>) -> Self {
        Self {
            base_url: base_url.into(),
            safe_origin: None,
            static_media_base: None,
            limiter: None,
        }
    }

    pub(crate) fn e621() -> Self {
        Self {
            safe_origin: Some(SAFE_ORIGIN.into()),
            static_media_base: Some(STATIC_MEDIA_BASE.into()),
            ..Self::default()
        }
    }
}

impl Default for ClientConfig {
    /// The e621 API base with optional destinations and limiter left unset.
    fn default() -> Self {
        Self::new(API_BASE)
    }
}

pub(crate) fn validate_base_url(value: &str, allow_loopback: bool) -> Result<Url, AsyncError> {
    let (_, remainder) = value.split_once("://").ok_or(AsyncError::InvalidBaseUrl)?;
    let authority = remainder.split(['/', '?', '#']).next().unwrap_or_default();
    if authority.is_empty()
        || authority.contains('@')
        || value.contains('\\')
        || value.chars().any(|ch| ch.is_ascii_control() || ch == ' ')
    {
        return Err(AsyncError::InvalidBaseUrl);
    }
    let url = Url::parse(value).map_err(|_| AsyncError::InvalidBaseUrl)?;
    let allowed_scheme = url.scheme() == "https"
        || ((cfg!(test) || allow_loopback)
            && url.scheme() == "http"
            && authority.split(':').next() == Some("127.0.0.1"));
    if !allowed_scheme
        || !url.has_host()
        || !url.username().is_empty()
        || url.password().is_some()
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return Err(AsyncError::InvalidBaseUrl);
    }
    Ok(url)
}

pub(crate) fn without_trailing_slash(url: Url) -> String {
    let mut value = String::from(url);
    value.truncate(value.trim_end_matches('/').len());
    value
}
