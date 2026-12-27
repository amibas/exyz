use std::future::Future;
use std::pin::Pin;
use std::sync::Mutex as SyncMutex;
use std::time::Duration;
use tokio::sync::Mutex;
use tokio::time::{sleep_until, Instant};

/// Paces requests to a normalized `scheme://host[:port]` origin.
pub trait AsyncRateLimiter: Send + Sync {
    /// Wait for one HTTP request to be allowed. The future may be dropped while waiting.
    fn acquire<'a>(&'a self, origin: &'a str) -> Pin<Box<dyn Future<Output = ()> + Send + 'a>>;

    /// Receives the parsed Retry-After delay from a 429 or 503 response.
    fn on_retry_after(&self, _origin: &str, _retry_after: Duration) {}
}

const SPACING: Duration = Duration::from_secs(1);
const MAX_COOLDOWN: Duration = Duration::from_secs(60);

pub(crate) struct DefaultLimiter {
    next: Mutex<Instant>,
    cooldown: SyncMutex<Instant>,
}

impl DefaultLimiter {
    pub(crate) fn new() -> Self {
        let now = Instant::now();
        Self {
            next: Mutex::new(now),
            cooldown: SyncMutex::new(now),
        }
    }
}

impl AsyncRateLimiter for DefaultLimiter {
    fn acquire<'a>(&'a self, _origin: &'a str) -> Pin<Box<dyn Future<Output = ()> + Send + 'a>> {
        Box::pin(async move {
            let mut next = self.next.lock().await;
            loop {
                let deadline = {
                    let cooldown = self.cooldown.lock().unwrap();
                    let deadline = (*next).max(*cooldown);
                    let now = Instant::now();
                    if deadline <= now {
                        *next = now + SPACING;
                        return;
                    }
                    deadline
                };
                // A response from an in-flight request can extend the cooldown while we wait.
                sleep_until(deadline).await;
            }
        })
    }

    fn on_retry_after(&self, _origin: &str, retry_after: Duration) {
        let deadline = Instant::now() + retry_after.min(MAX_COOLDOWN);
        let mut cooldown = self.cooldown.lock().unwrap();
        *cooldown = (*cooldown).max(deadline);
    }
}
