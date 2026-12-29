use std::collections::HashMap;
use std::future::{pending, Future};
use std::pin::Pin;
use std::sync::{Arc, Mutex as SyncMutex};
use std::time::Duration;

use tokio::sync::Mutex;
use tokio::time::{sleep_until, Instant};
use tokio_util::sync::CancellationToken;

tokio::task_local! {
    pub(crate) static REQUEST_CANCEL: CancellationToken;
}

pub(crate) struct Buckets {
    interval: Duration,
    by_key: SyncMutex<HashMap<String, Arc<Bucket>>>,
}

impl Buckets {
    pub fn new(interval: Duration) -> Self {
        Self {
            interval,
            by_key: SyncMutex::default(),
        }
    }

    fn for_key(&self, key: &str) -> Arc<Bucket> {
        let mut buckets = self.by_key.lock().unwrap();
        if let Some(bucket) = buckets.get(key) {
            return Arc::clone(bucket);
        }
        let bucket = Arc::new(Bucket::new(self.interval));
        buckets.insert(key.to_owned(), Arc::clone(&bucket));
        bucket
    }
}

struct Bucket {
    interval: Duration,
    next_allowed: Mutex<Instant>,
    // The protocol hooks report response headers synchronously, even while a waiter holds the FIFO gate.
    cooldown: SyncMutex<(Instant, Duration)>,
}

impl Bucket {
    fn new(interval: Duration) -> Self {
        let now = Instant::now();
        Self {
            interval,
            next_allowed: Mutex::new(now),
            cooldown: SyncMutex::new((now, Duration::ZERO)),
        }
    }

    async fn reserve(&self, token: &CancellationToken) -> bool {
        let mut next_allowed = self.next_allowed.lock().await;
        loop {
            let deadline = {
                let cooldown = self.cooldown.lock().unwrap();
                let now = Instant::now();
                let remaining = cooldown.1.saturating_sub(now - cooldown.0);
                // Recheck very long delays in chunks to avoid overflowing Instant.
                let deadline = (*next_allowed).max(now + remaining.min(Duration::from_secs(86400)));
                if deadline <= now {
                    if token.is_cancelled() {
                        return false;
                    }
                    *next_allowed = now + self.interval;
                    return true;
                }
                deadline
            };
            sleep_until(deadline).await;
        }
    }

    fn cooldown(&self, retry_after: Duration) {
        let mut cooldown = self.cooldown.lock().unwrap();
        let now = Instant::now();
        if retry_after > cooldown.1.saturating_sub(now - cooldown.0) {
            *cooldown = (now, retry_after);
        }
    }
}

pub(crate) struct SiteLimiter {
    buckets: Arc<Buckets>,
    alias: Option<Arc<Bucket>>,
}

impl SiteLimiter {
    pub fn new(buckets: Arc<Buckets>, limiter_key: Option<&str>) -> Self {
        let alias = limiter_key.map(|key| buckets.for_key(key));
        Self { buckets, alias }
    }

    fn bucket(&self, origin: &str) -> Arc<Bucket> {
        self.alias
            .as_ref()
            .map_or_else(|| self.buckets.for_key(origin), Arc::clone)
    }

    async fn acquire(&self, origin: &str) {
        let token = REQUEST_CANCEL.with(Clone::clone);
        let bucket = self.bucket(origin);
        let reserved = tokio::select! {
            biased;
            _ = token.cancelled() => false,
            reserved = bucket.reserve(&token) => reserved,
        };
        if !reserved {
            // The limiter hook returns unit. Keep it pending until dispatch drops it,
            // since returning would give the client permission to send.
            pending::<()>().await;
        }
    }

    fn on_retry_after(&self, origin: &str, delay: Duration) {
        self.bucket(origin).cooldown(delay);
    }
}

impl e621_api::AsyncRateLimiter for SiteLimiter {
    fn acquire<'a>(&'a self, origin: &'a str) -> Pin<Box<dyn Future<Output = ()> + Send + 'a>> {
        Box::pin(Self::acquire(self, origin))
    }

    fn on_retry_after(&self, origin: &str, delay: Duration) {
        Self::on_retry_after(self, origin, delay);
    }
}

impl floofgens_api::AsyncRateLimiter for SiteLimiter {
    fn acquire<'a>(&'a self, origin: &'a str) -> Pin<Box<dyn Future<Output = ()> + Send + 'a>> {
        Box::pin(Self::acquire(self, origin))
    }

    fn on_retry_after(&self, origin: &str, delay: Duration) {
        Self::on_retry_after(self, origin, delay);
    }
}

impl blep_api::AsyncRateLimiter for SiteLimiter {
    fn acquire<'a>(&'a self, origin: &'a str) -> Pin<Box<dyn Future<Output = ()> + Send + 'a>> {
        Box::pin(Self::acquire(self, origin))
    }

    fn on_retry_after(&self, origin: &str, delay: Duration) {
        Self::on_retry_after(self, origin, delay);
    }
}
