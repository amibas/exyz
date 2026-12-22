#![cfg(all(feature = "async", not(feature = "test-loopback")))]

use blep_api::{AsyncClient, Error};

#[test]
fn loopback_http_requires_the_explicit_test_feature() {
    assert!(matches!(
        AsyncClient::with_base_url("blep-api test", "http://127.0.0.1:1234"),
        Err(Error::Invalid)
    ));
}
