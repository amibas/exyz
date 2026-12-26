#![cfg(feature = "async")]

use blep_api::{AsyncClient, AsyncError};

#[test]
fn production_constructor_rejects_loopback_http() {
    assert!(matches!(
        AsyncClient::with_base_url("blep-api test", "http://127.0.0.1:1234"),
        Err(AsyncError::Invalid)
    ));
}

#[cfg(feature = "test-loopback")]
#[test]
fn explicit_test_constructor_allows_only_ipv4_loopback_http() {
    assert!(AsyncClient::with_test_base_url("blep-api test", "http://127.0.0.1:1234").is_ok());
    assert!(AsyncClient::with_test_base_url("blep-api test", "http://example.com:1234").is_err());
}
