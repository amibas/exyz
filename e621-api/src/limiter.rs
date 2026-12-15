use std::sync::Mutex;
use std::time::{Duration, Instant};

#[derive(Debug)]
pub(crate) struct RateLimiter {
    next_allowed: Mutex<Instant>,
    interval: Duration,
}

impl RateLimiter {
    pub(crate) fn new(interval: Duration) -> Self {
        Self {
            next_allowed: Mutex::new(Instant::now()),
            interval,
        }
    }

    pub(crate) fn acquire(&self) {
        let mut next_allowed = self
            .next_allowed
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let (wait, scheduled) = plan_slot(*next_allowed, Instant::now(), self.interval);
        if !wait.is_zero() {
            std::thread::sleep(wait);
        }
        // A suspended thread can wake well after its slot. Never send a catch-up burst.
        *next_allowed = scheduled.max(Instant::now() + self.interval);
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
