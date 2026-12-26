use std::future::Future;
use std::pin::Pin;
use std::time::Duration;

use tokio::sync::Mutex;
use tokio::time::{sleep_until, Instant};

/// Request pacing hook. A request waits here immediately before its HTTP send.
pub trait AsyncRateLimiter: Send + Sync {
    /// Acquire permission to send one request to the normalized origin.
    fn acquire<'a>(&'a self, origin: &'a str) -> Pin<Box<dyn Future<Output = ()> + Send + 'a>>;

    /// Observe a parsed Retry-After from a 429 or 503 response at this origin.
    fn on_retry_after(&self, _origin: &str, _retry_after: Duration) {}
}

pub(crate) struct FifoRateLimiter {
    next_allowed: Mutex<Instant>,
    interval: Duration,
}

impl FifoRateLimiter {
    pub(crate) fn new(interval: Duration) -> Self {
        Self {
            next_allowed: Mutex::new(Instant::now()),
            interval,
        }
    }
}

impl AsyncRateLimiter for FifoRateLimiter {
    fn acquire<'a>(&'a self, _origin: &'a str) -> Pin<Box<dyn Future<Output = ()> + Send + 'a>> {
        Box::pin(async {
            let mut next_allowed = self.next_allowed.lock().await;
            let (wait, scheduled) = plan_slot(*next_allowed, Instant::now(), self.interval);
            if !wait.is_zero() {
                sleep_until(*next_allowed).await;
            }
            // A delayed wake must not cause a burst of requests.
            *next_allowed = scheduled.max(Instant::now() + self.interval);
        })
    }
}

pub(crate) fn plan_slot(
    next_allowed: Instant,
    now: Instant,
    interval: Duration,
) -> (Duration, Instant) {
    if next_allowed > now {
        (next_allowed.duration_since(now), next_allowed + interval)
    } else {
        (Duration::ZERO, now + interval)
    }
}
