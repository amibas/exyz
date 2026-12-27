use std::time::Duration;

/// Error type returned by the async Floofgens API client, including retry metadata.
#[derive(thiserror::Error, Debug)]
pub enum AsyncError {
    #[error("invalid Floofgens request parameters")]
    Invalid,
    #[error("Floofgens returned HTTP {0}")]
    Status(u16),
    #[error("Floofgens returned HTTP {status}")]
    RateLimited { status: u16, retry_after: Duration },
    #[error("Floofgens authentication failed")]
    AuthenticationFailed,
    #[error("Floofgens rejected the operation")]
    Rejected,
    #[error("invalid Floofgens response")]
    Decode(#[from] serde_json::Error),
    #[error("Floofgens connection failed")]
    Network(#[source] reqwest::Error),
}

impl AsyncError {
    pub fn status(&self) -> Option<u16> {
        match self {
            Self::Status(status) | Self::RateLimited { status, .. } => Some(*status),
            Self::AuthenticationFailed => Some(401),
            _ => None,
        }
    }

    /// Delay requested by a 429 or 503 response with a valid Retry-After header (capped at 60s).
    pub fn retry_after(&self) -> Option<Duration> {
        match self {
            Self::RateLimited { retry_after, .. } => Some(*retry_after),
            _ => None,
        }
    }
}
