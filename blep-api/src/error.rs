use std::time::Duration;

#[derive(thiserror::Error, Debug)]
pub enum Error {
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

impl Error {
    pub fn status(&self) -> Option<u16> {
        match self {
            Error::Status(status) | Error::RateLimited { status, .. } => Some(*status),
            Error::AuthenticationFailed => Some(401),
            _ => None,
        }
    }

    /// The delay requested by a 429 or 503 response with a valid Retry-After header.
    pub fn retry_after(&self) -> Option<Duration> {
        match self {
            Error::RateLimited { retry_after, .. } => Some(*retry_after),
            _ => None,
        }
    }
}
