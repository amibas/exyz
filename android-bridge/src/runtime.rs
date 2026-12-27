use std::collections::HashMap;
use std::sync::{Arc, LazyLock, Mutex};
use std::time::Duration;

use tokio::runtime::{Builder, Runtime};
use tokio::time::Instant;
use tokio_util::sync::CancellationToken;

use crate::adapter::Auth;
use crate::blep::BlepAdapter;
use crate::dispatch::{dispatch, Operation};
use crate::e621::E621Adapter;
use crate::floofgens::FloofgensAdapter;
use crate::limiter::{Buckets, SiteLimiter, REQUEST_CANCEL};
use crate::wire::{BridgeError, ErrorCode, WireEnvelope};
use crate::USER_AGENT;

const DEFAULT_SPACING: Duration = Duration::from_millis(1000);
const TOMBSTONE_TTL: Duration = Duration::from_secs(30);

pub(crate) static RUNTIME: LazyLock<Runtime> = LazyLock::new(|| {
    Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
        .expect("cannot start the network bridge runtime")
});

pub(crate) static BRIDGE: LazyLock<Result<Bridge, BridgeError>> = LazyLock::new(|| {
    let e621 = e621_api::AsyncClient::new(USER_AGENT).map_err(|_| ErrorCode::Network)?;
    let blep = blep_api::AsyncClient::new(USER_AGENT).map_err(|_| ErrorCode::Network)?;
    let floofgens = floofgens_api::AsyncClient::new(USER_AGENT).map_err(|_| ErrorCode::Network)?;
    Ok(Bridge::with_clients(
        e621,
        blep,
        floofgens,
        DEFAULT_SPACING,
        [Some("e621"), None, Some("floofgens")],
    ))
});

pub(crate) struct Bridge {
    e621: E621Adapter,
    blep: BlepAdapter,
    floofgens: FloofgensAdapter,
    requests: Mutex<Requests>,
}

impl Bridge {
    pub fn with_clients(
        e621: e621_api::AsyncClient,
        blep: blep_api::AsyncClient,
        floofgens: floofgens_api::AsyncClient,
        spacing: Duration,
        [e621_key, blep_key, floofgens_key]: [Option<&str>; 3],
    ) -> Self {
        let buckets = Arc::new(Buckets::new(spacing));
        let e621 =
            e621.with_rate_limiter(Arc::new(SiteLimiter::new(Arc::clone(&buckets), e621_key)));
        let blep =
            blep.with_rate_limiter(Arc::new(SiteLimiter::new(Arc::clone(&buckets), blep_key)));
        let floofgens =
            floofgens.with_rate_limiter(Arc::new(SiteLimiter::new(buckets, floofgens_key)));
        Self {
            e621: E621Adapter(e621),
            blep: BlepAdapter(blep),
            floofgens: FloofgensAdapter(floofgens),
            requests: Mutex::default(),
        }
    }

    pub async fn request(&self, id: i64, site: &str, op: &str, auth: Auth<'_>) -> WireEnvelope {
        let token = match self.requests.lock().unwrap().start(id) {
            Ok(token) => token,
            Err(code) => return WireEnvelope::Err(code.into()),
        };
        let _registration = Registration {
            requests: &self.requests,
            id,
        };
        self.execute(token, site, Operation::Json(op), auth).await
    }

    async fn execute(
        &self,
        token: CancellationToken,
        site: &str,
        op: Operation<'_>,
        auth: Auth<'_>,
    ) -> WireEnvelope {
        REQUEST_CANCEL
            .scope(token.clone(), async {
                tokio::select! {
                    biased;
                    _ = token.cancelled() => WireEnvelope::Err(ErrorCode::Cancelled.into()),
                    result = async {
                        match site {
                            "e621" => dispatch(&self.e621, op, auth).await,
                            "blep" => dispatch(&self.blep, op, auth).await,
                            "floofgens" => dispatch(&self.floofgens, op, auth).await,
                            _ => WireEnvelope::Err(ErrorCode::BadRequest.into()),
                        }
                    } => result,
                }
            })
            .await
    }

    pub fn cancel(&self, id: i64) {
        // Release the registry before waking any request that may retire itself.
        let token = self.requests.lock().unwrap().cancel(id);
        if let Some(token) = token {
            token.cancel();
        }
    }
}

#[derive(Default)]
struct Requests {
    entries: HashMap<i64, RequestState>,
    last_prune: Option<Instant>,
}

enum RequestState {
    Active(CancellationToken),
    EarlyCancel,
    Completed(Instant),
}

impl RequestState {
    fn expired(&self, now: Instant) -> bool {
        match self {
            Self::Active(_) | Self::EarlyCancel => false,
            Self::Completed(expires) => *expires <= now,
        }
    }
}

impl Requests {
    fn prune(&mut self, id: i64, now: Instant) {
        if self
            .last_prune
            .is_none_or(|last| now >= last + TOMBSTONE_TTL)
        {
            self.entries.retain(|_, state| !state.expired(now));
            self.last_prune = Some(now);
        } else if self
            .entries
            .get(&id)
            .is_some_and(|state| state.expired(now))
        {
            self.entries.remove(&id);
        }
    }

    fn start(&mut self, id: i64) -> Result<CancellationToken, ErrorCode> {
        let now = Instant::now();
        self.prune(id, now);
        match self.entries.get(&id) {
            Some(RequestState::EarlyCancel) => {
                self.finish(id, now);
                Err(ErrorCode::Cancelled)
            }
            Some(_) => Err(ErrorCode::BadRequest),
            None => {
                let token = CancellationToken::new();
                self.entries.insert(id, RequestState::Active(token.clone()));
                Ok(token)
            }
        }
    }

    fn cancel(&mut self, id: i64) -> Option<CancellationToken> {
        let now = Instant::now();
        self.prune(id, now);
        match self.entries.get(&id) {
            Some(RequestState::Active(token)) => Some(token.clone()),
            Some(_) => None,
            None => {
                self.entries.insert(id, RequestState::EarlyCancel);
                None
            }
        }
    }

    fn finish(&mut self, id: i64, now: Instant) {
        self.entries
            .insert(id, RequestState::Completed(now + TOMBSTONE_TTL));
    }
}

struct Registration<'a> {
    requests: &'a Mutex<Requests>,
    id: i64,
}

impl Drop for Registration<'_> {
    fn drop(&mut self) {
        self.requests
            .lock()
            .unwrap()
            .finish(self.id, Instant::now());
    }
}
