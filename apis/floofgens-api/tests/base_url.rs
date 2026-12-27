use floofgens_api::{AsyncClient, AsyncError, ClientConfig};

#[test]
fn production_constructors_enforce_https_and_valid_user_agent() {
    assert_eq!(ClientConfig::default().base_url, "https://floofgens.net");
    assert!(AsyncClient::new("Exyz/0.15.0 (test)").is_ok());
    assert!(
        AsyncClient::with_base_url("Exyz/0.15.0 (test)", "https://floofgens.net/api///").is_ok()
    );

    for bad_ua in ["", "   ", "Exyz\r\nInjected: 1"] {
        assert!(
            matches!(AsyncClient::new(bad_ua), Err(AsyncError::Invalid)),
            "accepted user-agent {bad_ua:?}"
        );
    }

    for bad_url in [
        "http://floofgens.net",
        "http://127.0.0.1:1234",
        "http://localhost:1234",
        "http://127.0.0.2:1234",
        "http://127.1:1234",
        "http://[::1]:1234",
        "https:///floofgens.net",
        "https://",
        "https://demo@floofgens.net",
        "https://@floofgens.net",
        "https://floofgens.net?mode=extended",
        "https://floofgens.net#frag",
        "https://floofgens.net\\api",
        "https://floofgens.net/with space",
    ] {
        assert!(
            matches!(
                AsyncClient::with_base_url("Exyz/0.15.0 (test)", bad_url),
                Err(AsyncError::Invalid)
            ),
            "production constructor accepted {bad_url}"
        );
        assert!(
            matches!(
                AsyncClient::with_config("Exyz/0.15.0 (test)", ClientConfig::new(bad_url)),
                Err(AsyncError::Invalid)
            ),
            "production with_config accepted {bad_url}"
        );
    }
}

#[cfg(feature = "test-loopback")]
#[test]
fn explicit_test_constructors_allow_only_ipv4_loopback_http_or_https() {
    assert!(AsyncClient::with_test_base_url("Exyz/0.15.0 (test)", "http://127.0.0.1:1234").is_ok());
    assert!(AsyncClient::with_test_config(
        "Exyz/0.15.0 (test)",
        ClientConfig::new("http://127.0.0.1:1234/api///"),
    )
    .is_ok());
    assert!(AsyncClient::with_test_base_url("Exyz/0.15.0 (test)", "https://floofgens.net").is_ok());

    for bad_url in [
        "http://floofgens.net",
        "http://example.com:1234",
        "http://localhost:1234",
        "http://127.0.0.2:1234",
        "http://[::1]:1234",
    ] {
        assert!(
            matches!(
                AsyncClient::with_test_base_url("Exyz/0.15.0 (test)", bad_url),
                Err(AsyncError::Invalid)
            ),
            "test constructor accepted {bad_url}"
        );
    }
}
