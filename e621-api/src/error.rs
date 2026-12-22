use std::time::Duration;

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("user agent must not be empty or contain invalid header characters")]
    InvalidUserAgent,
    #[error("invalid API base URL")]
    InvalidBaseUrl,
    #[error("HTTP request failed: {kind}")]
    Http { kind: &'static str },
    #[error("server returned HTTP status {status}")]
    Status { status: u16 },
    #[error("server returned HTTP status {status}")]
    RateLimited { status: u16, retry_after: Duration },
    #[error("failed to parse server response: {kind}")]
    Json { kind: &'static str },
    #[error("authentication failed")]
    AuthenticationFailed,
    #[error("server rejected the request")]
    RequestRejected,
    #[error("file operation failed")]
    Io(#[from] std::io::Error),
    #[error("upload rejected: {reason}")]
    UploadRejected {
        reason: String,
        location: Option<String>,
        post_id: Option<u64>,
    },
}

impl Error {
    /// HTTP status code for errors caused by a non-success response.
    pub fn status(&self) -> Option<u16> {
        match self {
            Error::Status { status } | Error::RateLimited { status, .. } => Some(*status),
            Error::AuthenticationFailed => Some(401),
            _ => None,
        }
    }

    /// Retry-After delay supplied by an HTTP 429 or 503 response.
    pub fn retry_after(&self) -> Option<Duration> {
        match self {
            Error::RateLimited { retry_after, .. } => Some(*retry_after),
            _ => None,
        }
    }
}
