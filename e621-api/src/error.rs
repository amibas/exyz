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
