# Evolve Structured JNI with `kotlinx.serialization` Over UniFFI

Keep Exyz's Rust–Kotlin network bridge on a narrow hand-written JNI seam using structured JSON envelopes decoded with dedicated `kotlinx.serialization` network DTOs (decoupled from local Room `PostJson` and **Backup** `BackupJson`), paired with an explicit request-ID cancellation seam, rather than adopting UniFFI. Because Exyz targets Android only with a small set of built-in **Sites** behind a narrow action interface, structured JNI avoids JNA runtime overhead, `uniffi-bindgen` / AGP 9 generated-source tooling complexity, and open UniFFI async cancellation defects while preserving independent evolution of network and local storage formats.

## Considered Options

- **UniFFI `v0.33.0` (standard JNA Kotlin backend)**: Generates Kotlin data classes, errors, and `suspend` wrappers from Rust macros, but adds `net.java.dev.jna:jna@aar` (~294 KiB compressed for Exyz's two ABIs with zero bundled R8 keep rules), requires `java_8_compatible = true` for `minSdk = 26`, introduces host `uniffi-bindgen` and AGP 9 generated-source wiring into `buildRust`, and currently suffers from a ready-then-cancel `RustBuffer` leak (`mozilla/uniffi-rs#3009`) plus single-threaded `async_compat` Tokio fallback behavior.
- **Experimental `uniffi-bindgen-kotlin-jni` backend**: Eliminates JNA, but uses non-cancellable `suspendCoroutine` and has an open deadlock/ANR bug (`mozilla/uniffi-rs#2953`).
- **Sharing `@Serializable` DTOs between network bridge and local Room persistence**: Reduces duplicate **Post** data classes, but couples network wire schema evolution to legacy on-device bookmark and **Browsing History** compatibility fields (such as `relationshipsKnown`).

## Consequences

- Rust and Kotlin maintain hand-written bridge DTOs and a structured error envelope (carrying error code, HTTP status, and normalized `Retry-After` milliseconds), eliminating hand-written `org.json` parsing from network gateways without touching Room `PostJson` or **Backup** `BackupJson`.
- `buildRust` stays free of external bindgen binaries and keeps default dual-ABI (`arm64-v8a`, `x86_64`) `--release` 16 KB-aligned builds for CI, while adding opt-in local `-PrustAbis` / `-PrustProfile` overrides guarded against accidental Release builds.
- Revisit UniFFI only if Exyz later adds a second foreign client runtime (such as iOS or desktop) or once a direct-JNI Kotlin backend exits experimental status with cancellation and deadlock defects resolved.
