use std::time::Duration;

/// Error type retained by the synchronous `Client` API.
#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("user agent must not be empty or contain invalid header characters")]
    InvalidUserAgent,
    #[error("HTTP request failed: {kind}")]
    Http { kind: &'static str },
    #[error("server returned HTTP status {status}")]
    Status { status: u16 },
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
            Error::Status { status } => Some(*status),
            Error::AuthenticationFailed => Some(401),
            _ => None,
        }
    }
}

/// Error type returned by the async API, including retry and configuration metadata.
#[derive(Debug, thiserror::Error)]
pub enum AsyncError {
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

impl AsyncError {
    pub fn status(&self) -> Option<u16> {
        match self {
            Self::Status { status } | Self::RateLimited { status, .. } => Some(*status),
            Self::AuthenticationFailed => Some(401),
            _ => None,
        }
    }

    /// Retry-After delay supplied by an HTTP 429 or 503 response.
    pub fn retry_after(&self) -> Option<Duration> {
        match self {
            Self::RateLimited { retry_after, .. } => Some(*retry_after),
            _ => None,
        }
    }
}

impl From<AsyncError> for Error {
    fn from(error: AsyncError) -> Self {
        match error {
            AsyncError::InvalidUserAgent => Self::InvalidUserAgent,
            AsyncError::InvalidBaseUrl => Self::Http {
                kind: "invalid API base URL",
            },
            AsyncError::Http { kind } => Self::Http { kind },
            AsyncError::Status { status } | AsyncError::RateLimited { status, .. } => {
                Self::Status { status }
            }
            AsyncError::Json { kind } => Self::Json { kind },
            AsyncError::AuthenticationFailed => Self::AuthenticationFailed,
            AsyncError::RequestRejected => Self::RequestRejected,
            AsyncError::Io(error) => Self::Io(error),
            AsyncError::UploadRejected {
                reason,
                location,
                post_id,
            } => Self::UploadRejected {
                reason,
                location,
                post_id,
            },
        }
    }
}
