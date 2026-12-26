use std::time::Duration;

/// Error type retained by the synchronous `Client` API.
#[derive(thiserror::Error, Debug)]
pub enum Error {
    #[error("invalid Blep request parameters")]
    Invalid,
    #[error("Blep returned HTTP {0}")]
    Status(u16),
    #[error("Blep authentication failed")]
    AuthenticationFailed,
    #[error("Blep rejected the operation")]
    Rejected,
    #[error("invalid Blep response")]
    Decode(#[from] serde_json::Error),
    #[error("Blep connection failed")]
    Network(#[source] reqwest::Error),
    #[error("Blep file error")]
    Io(#[from] std::io::Error),
    #[error("Blep rejected upload: {reason}")]
    UploadRejected {
        reason: String,
        location: Option<String>,
        post_id: Option<u64>,
    },
}

impl Error {
    pub fn status(&self) -> Option<u16> {
        match self {
            Self::Status(status) => Some(*status),
            Self::AuthenticationFailed => Some(401),
            _ => None,
        }
    }
}

/// Error type returned by the async API, including retry metadata.
#[derive(thiserror::Error, Debug)]
pub enum AsyncError {
    #[error("invalid Blep request parameters")]
    Invalid,
    #[error("Blep returned HTTP {0}")]
    Status(u16),
    #[error("Blep returned HTTP {status}")]
    RateLimited { status: u16, retry_after: Duration },
    #[error("Blep authentication failed")]
    AuthenticationFailed,
    #[error("Blep rejected the operation")]
    Rejected,
    #[error("invalid Blep response")]
    Decode(#[from] serde_json::Error),
    #[error("Blep connection failed")]
    Network(#[source] reqwest::Error),
    #[error("Blep file error")]
    Io(#[from] std::io::Error),
    #[error("Blep rejected upload: {reason}")]
    UploadRejected {
        reason: String,
        location: Option<String>,
        post_id: Option<u64>,
    },
}

impl AsyncError {
    pub fn status(&self) -> Option<u16> {
        match self {
            Self::Status(status) | Self::RateLimited { status, .. } => Some(*status),
            Self::AuthenticationFailed => Some(401),
            _ => None,
        }
    }

    /// The delay requested by a 429 or 503 response with a valid Retry-After header.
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
            AsyncError::Invalid => Self::Invalid,
            AsyncError::Status(status) | AsyncError::RateLimited { status, .. } => {
                Self::Status(status)
            }
            AsyncError::AuthenticationFailed => Self::AuthenticationFailed,
            AsyncError::Rejected => Self::Rejected,
            AsyncError::Decode(error) => Self::Decode(error),
            AsyncError::Network(error) => Self::Network(error),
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
