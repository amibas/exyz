# UniFFI vs Structured JNI on AGP 9.5.3 and Kotlin 2.5.0

- **Ticket**: [Research UniFFI vs structured JNI on AGP 9.5 and Kotlin 2.5](https://github.com/amibas/exyz/issues/68)
- **Parent Map**: [Multi-Site Architecture and Rust Network Bridge Evolution](https://github.com/amibas/exyz/issues/67)
- **Date**: 2026-12-21

## Summary

On Exyz's Android-only stack (AGP 9.5.3, Kotlin 2.5.0, Gradle 9.9.4, `minSdk = 26`, NDK `27.2.12479018`, Rust edition 2021, custom `buildRust` without `cargo-ndk`, and `-Wl,-z,max-page-size=16384`), **evolving the existing hand-written JNI bridge to a structured JSON envelope with `kotlinx.serialization` 1.13.0 and an explicit request-ID / `CancellationToken` seam** avoids the primary-source friction points of UniFFI `v0.33.0`:

- **Async & cancellation**: UniFFI's standard JNA Kotlin async helper (`uniffiRustCallAsync`) uses `suspendCancellableCoroutine` without registering `invokeOnCancellation` / `cancelFunc`; it relies on `finally { freeFunc(rustFuture) }` to drop the future, which currently leaks already-lowered `RustBuffer` results on ready-then-cancel ([mozilla/uniffi-rs#3009](https://github.com/mozilla/uniffi-rs/issues/3009)). Its Tokio integration uses `async_compat::Compat` (a global single-threaded fallback runtime context unless `multi-thread` is enabled), not a dedicated Tokio worker pool. Its experimental direct-JNI backend (`uniffi-bindgen-kotlin-jni`) uses non-cancellable `suspendCoroutine` and has an open deadlock/ANR bug ([mozilla/uniffi-rs#2953](https://github.com/mozilla/uniffi-rs/issues/2953)). **Both** UniFFI and structured JNI require moving away from `reqwest::blocking` before in-flight HTTP requests can be cancelled.
- **Packaging & runtime**: UniFFI's standard backend requires `net.java.dev.jna:jna@aar`. JNA `5.19.1` (latest on Maven Central) is **16 KB page-size and RELRO compliant** for both `arm64-v8a` and `x86_64` (measured directly below), but adds **525,093 bytes** as an AAR (`classes.jar`: 223,133 bytes uncompressed; `libjnidispatch.so`: 176,520 bytes `arm64-v8a` + 126,912 bytes `x86_64` uncompressed; 294,033 bytes compressed before R8/dex). It ships **zero consumer ProGuard rules**, requiring broad manual reflection keep rules if R8 minification is later enabled. Because `minSdk = 26` is below API 28, UniFFI `v0.33.0` also requires `java_8_compatible = true`.
- **Build integration**: AGP 9.5.3 enables built-in Kotlin by default; generated Kotlin sources must use `variant.sources.kotlin!!.addGeneratedSourceDirectory(...)` or `android.sourceSets.main.kotlin.directories` (not the legacy `android.libraryVariants` / `sourceSet.java.srcDir` snippet in UniFFI's docs). Integrating `uniffi-bindgen` adds a new host binary dependency, cross-OS formatting variance (`ktfmt` vs `--no-format`), and either post-build symbol extraction (interacting with `strip = true`) or the brand-new `uniffi_parse_rs` source parser.
- **Errors & schema evolution**: Neither `e621-api` nor `blep-api` currently preserves HTTP response headers such as `Retry-After`, and `android-bridge` collapses all errors to 8 `&'static str` codes thrown as `IOException`. Both approaches require capturing HTTP status and `Retry-After` before discarding `Response`. UniFFI's positional `RustBuffer` encoding has no forward/backward schema tolerance (appropriate only inside an atomically built APK, not for persisted Room/Backup JSON), whereas `kotlinx.serialization` offers `ignoreUnknownKeys`, defaults, and `coerceInputValues` and shares models with local storage.

---

## Baseline Repository Facts

Verified directly from repository files on `main`:

- **Android/Gradle toolchain** (`app/build.gradle.kts`, `gradle/wrapper/gradle-wrapper.properties`, `gradle.properties`):
  - AGP `9.5.3`, Gradle `9.9.4`, built-in Kotlin enabled (no `org.jetbrains.kotlin.android` applied; declared `version "2.5.0" apply false`), aligned to Kotlin `2.5.0` via `org.jetbrains.kotlin.plugin.compose` `2.5.0`.
  - `compileSdk` `37.1`, `targetSdk` `37`, `minSdk = 26`, `ndkVersion = "27.2.12479018"`, `abiFilters += listOf("arm64-v8a", "x86_64")`, Java 17 source/target.
  - No `buildTypes { release { isMinifyEnabled = true } }` block and no `app/proguard*.pro` files exist today.
  - Custom `buildRust` task drives `cargo build --locked --release -p exyz-bridge --target <triple>` via `ProcessBuilder` (no `cargo-ndk`), setting `RUSTFLAGS="-C link-arg=--target=<triple>26 -C link-arg=-Wl,-z,max-page-size=16384"`.
  - Host LLVM selection checks `os.name` for `windows-x86_64` (`.exe` suffix), `darwin-x86_64`, and `linux-x86_64`.
  - `buildRust` declares inputs for `e621-api/src`, `blep-api/src`, `android-bridge/src`, root `Cargo.toml`/`Cargo.lock`, the three crate `Cargo.toml` files, and `appUserAgent`; outputs go to `layout.buildDirectory.dir("generated/rust")`, registered via `sourceSets.getByName("main").jniLibs.directories.add(...)`.
- **CI** (`.github/workflows/android.yml`, `.github/gradle-ci.sh`):
  - Runs on `ubuntu-24.04` only (no Windows CI job currently), with Temurin JDK 17, `platforms/android-37.1`, `build-tools/36.0.0`, `ndk/27.2.12479018`, `rustup default stable`, targets `aarch64-linux-android` and `x86_64-linux-android`.
  - Runs `cargo fmt --all --check`, `cargo test --locked --workspace`, then `.github/gradle-ci.sh` (`--no-daemon --build-cache --parallel --max-workers=4`), followed by `apksigner verify`, `zipalign -c -P 16 4 "$apk"`, and presence checks for `lib/{arm64-v8a,x86_64}/libexyz_bridge.so`.
- **Rust workspace** (`Cargo.toml`, `Cargo.lock`, `e621-api/Cargo.toml`, `blep-api/Cargo.toml`, `android-bridge/Cargo.toml`):
  - Edition `2021`; `[profile.release]` enables `strip = true` and `lto = "thin"`.
  - `e621-api` and `blep-api` (Apache-2.0) depend on `reqwest = { version = "0.12", default-features = false, features = ["blocking", "multipart", "rustls-tls"] }` (resolved `0.12.28`; `tokio` `1.54.2` is already present transitively in `Cargo.lock`).
  - `android-bridge` (`exyz-bridge`, `cdylib`, GPL-3.0-only) depends on `jni = "0.21"`, `serde = "1"`, and `serde_json = "1"`.
- **Current Kotlin/Rust boundary** (`app/src/main/java/net/exyz/app/Native.kt`, `android-bridge/src/lib.rs`, `app/src/main/java/net/exyz/app/state/ErrorMessages.kt`):
  - `NativeClient.request` wraps the blocking `external fun request(...)` in `withContext(Dispatchers.IO)`, checks `isCurrent()` only before entering native code, and serializes `Site.BLEP` calls through `BlepRequestLane` (1 s spacing with `Mutex`, `delay`, and `ensureActive()`).
  - `e621-api/src/client.rs` (`send_checked`, lines 1064–1073) and `blep-api/src/client.rs` (`send`, lines 105–115) discard `response.headers()` when returning `Error::Status { status }` / `Error::Status(u16)`. No `Retry-After` references exist anywhere in the repo.
  - `android-bridge/src/lib.rs` (`translate_e621`, `translate_blep`, lines 113–145) maps all errors to 8 `&'static str` codes (`"auth"`, `"denied"`, `"not_found"`, `"page_limit"`, `"bad_request"`, `"limited"`, `"decode"`, `"network"`), thrown as `java/io/IOException` (line 1024). `ErrorMessages.kt` switches on `error.message`.
  - Kotlin JSON parsing uses `org.json.JSONObject` / `JSONArray`; `kotlinx.serialization` is not yet configured.

---

## 1. Async & Cancellation

### How UniFFI `v0.33.0` (JNA Kotlin backend) executes and cancels Rust futures

- **Foreign-driven polling**: `uniffi_bindgen/src/bindings/kotlin/templates/Async.kt` ([v0.33.0](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_bindgen/src/bindings/kotlin/templates/Async.kt)) generates `uniffiRustCallAsync`, which loops over `suspendCancellableCoroutine<Byte>`, calls `pollFunc(rustFuture, uniffiRustFutureContinuationCallbackImpl, handle)`, calls `completeFunc` once `UNIFFI_RUST_FUTURE_POLL_READY` is returned, and calls `freeFunc(rustFuture)` in `finally`.
- **No `cancelFunc` / `invokeOnCancellation` wiring in JNA Kotlin**: Although `uniffi_core::ffi::rustfuture::rust_future_cancel` exists ([v0.33.0](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_core/src/ffi/rustfuture/mod.rs)), `uniffiRustCallAsync` in `Async.kt` and `call_async` in `macros.kt` ([v0.33.0](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_bindgen/src/bindings/kotlin/templates/macros.kt)) do **not** pass `cancelFunc` or register `continuation.invokeOnCancellation`.
- **Cancellation path**: When the Kotlin coroutine's `Job` is cancelled while suspended, `suspendCancellableCoroutine`'s prompt cancellation guarantee ([kotlinx.coroutines docs](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/suspend-cancellable-coroutine.html)) throws `CancellationException`, skips `completeFunc`, and executes `finally { freeFunc(rustFuture) }`.
- **Inside `RustFuture::free()`** (`uniffi_core/src/ffi/rustfuture/future.rs`, [v0.33.0](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_core/src/ffi/rustfuture/future.rs); `scheduler.rs`, [v0.33.0](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_core/src/ffi/rustfuture/scheduler.rs)):
  1. `self.scheduler.cancel()` transitions state to `Cancelled`, **releases the internal `Mutex` before invoking the stored callback** (avoiding ABBA deadlocks), and invokes the callback with `RustFuturePoll::Ready`, removing the entry from `uniffiContinuationHandleMap`.
  2. `self.future.lock().unwrap().free()` sets `self.future = None; self.result = None;` on the **cancelling coroutine's thread**. If called from `Dispatchers.Main` without `withContext(Dispatchers.IO)`, lock contention and future drop run on the main thread.
- **Tokio thread model (`async_compat`)**: `uniffi_macros/src/export/scaffolding.rs` wraps Tokio-flavored exported async functions in `::uniffi::deps::async_compat::Compat::new(...)`. Per [`async-compat` 0.2.7 docs](https://docs.rs/async-compat/latest/async_compat/), `Compat` does **not** run the future on a Tokio worker pool — it only sets a thread-local context pointing to a global fallback Tokio runtime (**single-threaded by default** unless the `multi-thread` feature is enabled, where `block_in_place` panics on single-threaded). Polling occurs synchronously on whichever Kotlin thread calls `pollFunc` or whichever waker thread resumes the loop.
- **Dropped-future vs spawned-task semantics**: Dropping the inner `Pin<Box<dyn Future>>` cancels a pure `async` future at its last `.await` point. However, if code calls `tokio::spawn`, dropping the `JoinHandle` **detaches** the task rather than aborting it ([`tokio::task::JoinHandle`](https://docs.rs/tokio/latest/tokio/task/struct.JoinHandle.html)), and `spawn_blocking` tasks cannot be aborted once started ([`tokio::task` cancellation](https://docs.rs/tokio/latest/tokio/task/index.html#cancellation)).
- **Open upstream issues affecting `v0.33.0`**:
  - **Memory leak on ready-then-cancel** ([mozilla/uniffi-rs#3009](https://github.com/mozilla/uniffi-rs/issues/3009), open): Because `Async.kt` skips `completeFunc` on cancellation, if `WrappedFuture` already produced `Poll::Ready(Ok(lowered))` (e.g., a `RustBuffer`), `free()` drops `Option<Result<FfiType, RustCallStatus>>` without running `RustBuffer::destroy()`, leaking the bytes.
  - **Panic-on-drop process abort**: Fixed on `main` only *after* `v0.33.0` per [`CHANGELOG.md`](https://github.com/mozilla/uniffi-rs/blob/main/CHANGELOG.md) ("A panic while dropping an async future is now caught... Previously, it aborted the process.").
  - **Experimental `uniffi-bindgen-kotlin-jni`** (added in `v0.33.0`, [README](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi-bindgen-kotlin-jni/README.md)): Uses `kotlin.coroutines.suspendCoroutine` instead of `suspendCancellableCoroutine` ([`Async.kt`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi-bindgen-kotlin-jni/src/bindings/templates/ffi/Async.kt)), losing prompt cancellation. Its generated Rust scaffolding ([`async.rs`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi-bindgen-kotlin-jni/src/scaffolding/templates/async.rs)) wraps `uniffi::Scheduler` in an extra `std::sync::Mutex` held across callback invocation, causing main-thread deadlock/ANRs (16 of 21 ANR traces blocked inside `rustFutureCancel*` in [mozilla/uniffi-rs#2953](https://github.com/mozilla/uniffi-rs/issues/2953), open).

### Comparison with manual `CancellationToken` over structured JNI

| Dimension | UniFFI `v0.33.0` (JNA) | UniFFI `v0.33.0` (experimental JNI) | Structured JNI + Tokio `CancellationToken` |
| --- | --- | --- | --- |
| Cancels `reqwest::blocking` mid-flight? | No | No | No (requires async HTTP in Rust) |
| Cancels async `reqwest` future | Yes (via `free()` dropping future at last `.await`) | No prompt cancellation (`suspendCoroutine`) | Yes (`tokio::select!` with [`CancellationToken`](https://docs.rs/tokio-util/latest/tokio_util/sync/struct.CancellationToken.html) or `AbortHandle`) |
| Thread / runtime ownership | Foreign caller polls; `async_compat` global fallback (single-thread default) | Same + outer `Mutex` contention ([#2953](https://github.com/mozilla/uniffi-rs/issues/2953)) | Bridge-owned Tokio runtime with explicit worker count |
| Ready-then-cancel leak risk | Yes ([#3009](https://github.com/mozilla/uniffi-rs/issues/3009)) | Avoided if `complete` runs, but un-cancellable | No (bridge drops owned Rust result directly) |
| Cancel-path main-thread blocking | `free()` runs on cancelling thread (locks `Mutex<WrappedFuture>` + drops) | Deadlock/ANR under mutex contention ([#2953](https://github.com/mozilla/uniffi-rs/issues/2953)) | `token.cancel()` is fast, non-blocking, lock-free signal |

Exact cancellation latency (milliseconds from `Job.cancel()` to socket close) was **not** benchmarked in this research ticket; under both designs with async `reqwest`, latency is bounded by the next `.await` / poll point on the executor.

**Implication for [Multi-Site Architecture and Rust Network Bridge Evolution](https://github.com/amibas/exyz/issues/67)**: Because the map requires preserving the synchronous public API of `e621-api` and `blep-api`, true mid-flight cancellation requires either an additive async client layer or a separate async HTTP path in `android-bridge` / the crates. That work is orthogonal to choosing UniFFI vs JNI.

---

## 2. Android Packaging & Runtime

### JNA requirement, measured overhead, and 16 KB page-size compliance

- Standard UniFFI Kotlin bindings load native code via JNA direct mapping (`Native.register(...)` in [`NamespaceLibraryTemplate.kt`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_bindgen/src/bindings/kotlin/templates/NamespaceLibraryTemplate.kt)).
- While UniFFI's [`gradle.md`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/docs/manual/src/kotlin/gradle.md) still cites `net.java.dev.jna:jna:5.12.0@aar`, Android 16 KB page-size support requires **JNA 5.17.0+** (`5.16.0` fixed [#1618](https://github.com/java-native-access/jna/issues/1618); `5.17.0` fixed [#1647](https://github.com/java-native-access/jna/issues/1647) per [`CHANGES.md`](https://raw.githubusercontent.com/java-native-access/jna/5.19.1/CHANGES.md)). Latest release on Maven Central is **`5.19.1`** (2026-06-12, [`maven-metadata.xml`](https://repo.maven.apache.org/maven2/net/java/dev/jna/jna/maven-metadata.xml)).
- Google Play requires 16 KB page-size support for API 35+ app updates starting **February 1, 2027** ([Android Developers: page sizes](https://developer.android.com/guide/practices/page-sizes)).
- **Direct measurement of `net.java.dev.jna:jna:5.19.1@aar`** (`https://repo.maven.apache.org/maven2/net/java/dev/jna/jna/5.19.1/jna-5.19.1.aar`):
  - Total AAR size: **525,093 bytes** (~513 KiB; includes unused `armeabi`, `armeabi-v7a`, `mips`, `mips64`, `x86` libraries filtered out by Exyz's `abiFilters`).
  - `classes.jar`: **223,133 bytes** uncompressed (**205,779 bytes** compressed in AAR).
  - `jni/arm64-v8a/libjnidispatch.so`: **176,520 bytes** uncompressed (**43,204 bytes** compressed); `PT_LOAD` alignments **`0x4000`** (16 KB); `GNU_RELRO` at `0x2bb98` with `memsz = 0x468` (end **`0x2c000`**, `0x2c000 % 0x4000 == 0` — **RELRO 16 KB compliant**).
  - `jni/x86_64/libjnidispatch.so`: **126,912 bytes** uncompressed (**45,050 bytes** compressed); `PT_LOAD` alignments **`0x4000`** (16 KB); `GNU_RELRO` at `0x1fb00` with `memsz = 0x500` (end **`0x20000`**, `0x20000 % 0x4000 == 0` — **RELRO 16 KB compliant**).
  - Per-ABI `libjnidispatch.so` + `classes.jar` for Exyz's two ABIs totals **526,565 bytes** uncompressed (**294,033 bytes** compressed) before R8/dex compilation.
  - Note: `libexyz_bridge.so` binary-size delta from adding UniFFI scaffolding vs hand-written JNI was **not** compiled/measured here.
- **R8 / ProGuard keep rules**:
  - Verified directly inside `jna-5.19.1.aar`: `classes.jar` contains **zero consumer ProGuard/R8 rule files**.
  - JNA's official FAQ ([`jna@5.19.1/www/FrequentlyAskedQuestions.md`](https://raw.githubusercontent.com/java-native-access/jna/5.19.1/www/FrequentlyAskedQuestions.md)) instructs apps using shrinking to add:
    ```proguard
    -dontwarn java.awt.*
    -keep class com.sun.jna.* { *; }
    -keep class * extends com.sun.jna.* { *; }
    -keepclassmembers class * extends com.sun.jna.* { public *; }
    ```
  - By contrast, `kotlinx.serialization` bundles default consumer ProGuard rules ([Kotlin serialization docs](https://kotlinlang.org/docs/serialization-get-started.html)); extra rules are only needed for serializable classes with named companion objects. Exyz currently has no `isMinifyEnabled = true` block, so keep-rule debt would surface when release shrinking is enabled.
- **`minSdk = 26` and `java_8_compatible`**:
  - UniFFI `v0.33.0` renamed `disable_java_cleaner` to `java_8_compatible` ([`CHANGELOG.md`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/CHANGELOG.md)) and documents: *"Set this on Android if your minSdk is below 28"* ([`kotlin/configuration.md`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/docs/manual/src/kotlin/configuration.md)).
  - With `minSdk = 26`, Exyz must enable `java_8_compatible = true` (falling back to `UniffiJnaCleaner` in [`ObjectCleanerHelper.kt`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_bindgen/src/bindings/kotlin/templates/ObjectCleanerHelper.kt)) or raise `minSdk` to 28. Even with `java_8_compatible = false`, [`ObjectCleanerHelperAndroid.kt`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_bindgen/src/bindings/kotlin/templates/ObjectCleanerHelperAndroid.kt) falls back to `UniffiJnaCleaner` on API 26–33 and uses `android.system.SystemCleaner` only on API 34+ (`UPSIDE_DOWN_CAKE`).
- **Runtime alternatives**:
  - **`uniffi-bindgen-kotlin-jni`** (`v0.33.0`): Eliminates JNA, but is explicitly experimental ("very fresh so use at your own risk"), adds `uniffi-bindgen-kotlin-jni-runtime`, and suffers from open issues [#2953](https://github.com/mozilla/uniffi-rs/issues/2953) and non-cancellable `suspendCoroutine`.
  - **Gobley `v0.3.7`** ([docs](https://gobley.dev/docs/bindgen/), [`libs.versions.toml`](https://raw.githubusercontent.com/gobley/gobley/v0.3.7/gradle/libs.versions.toml)): Still depends on JNA (`5.18.1`) on Android/JVM, requires `kotlin("plugin.atomicfu")`, pins `uniffi = "0.29.4"` and `kotlin = "2.1.10"` (behind Exyz's Kotlin `2.5.0` and UniFFI `0.33.0`), and has open Android KMP plugin issues ([#153](https://github.com/gobley/gobley/issues/153), [#225](https://github.com/gobley/gobley/issues/225)).
  - **Structured JNI (`jni` `0.21`)**: Zero extra AAR, zero extra `.so`, zero JNA reflection keep rules, already verified 16 KB aligned in CI via `zipalign -c -P 16 4 "$apk"`.

---

## 3. Build Integration (AGP 9.5.3, Kotlin 2.5.0, Custom `buildRust`)

### Toolchain compatibility

- **AGP 9.5.3 + built-in Kotlin**: AGP 9.0+ enables built-in Kotlin by default ([Android Developers](https://developer.android.com/build/migrate-to-built-in-kotlin)). AGP 9.5.3's POM defaults to KGP `2.2.10` (`com.android.tools.build:gradle:9.5.3`), while Exyz's `org.jetbrains.kotlin.plugin.compose` `2.5.0` aligns KGP to `2.5.0` automatically.
- **Version-matrix note**: Kotlin `2.5.0` docs ([`gradle-configure-project.html`](https://kotlinlang.org/docs/gradle-configure-project.html)) list Gradle `8.14–9.8.1` and AGP `8.8.2–9.4.1` as fully tested ranges, though Exyz already builds green on CI with Gradle `9.9.4`, AGP `9.5.3`, and Kotlin `2.5.0` ([run 50824320663](https://github.com/amibas/exyz/actions/runs/50824320663)).
- **Generated Kotlin source registration**: Under AGP 9 built-in Kotlin, adding generated Kotlin directories to `kotlin.sourceSets` or `android.sourceSets.*.java` is unsupported. Projects must use `android.sourceSets.named("main") { kotlin.directories += ... }` or the Variant API `variant.sources.kotlin!!.addGeneratedSourceDirectory(taskProvider, ...)` ([Migrate to built-in Kotlin](https://developer.android.com/build/migrate-to-built-in-kotlin)). UniFFI `v0.33.0`'s [`kotlin/gradle.md`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/docs/manual/src/kotlin/gradle.md) still shows legacy `android.libraryVariants.all` and `sourceSet.java.srcDir`, which does not work on AGP 9.
- **`kotlinx.serialization` readiness**: `org.jetbrains.kotlin:kotlin-serialization:2.5.0` and `org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0` are both published on Maven Central ([Kotlin serialization docs](https://kotlinlang.org/docs/serialization-get-started.html)). Adding them requires no custom Gradle task or extra host binary.

### Integrating `uniffi-bindgen` without `cargo-ndk`

- **Two bindgen modes in `v0.33.0`** ([`CHANGELOG.md`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/CHANGELOG.md), [`uniffi/src/cli/uniffi_bindgen.rs`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi/src/cli/uniffi_bindgen.rs), [`bindings.md`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/docs/manual/src/bindings.md)):
  1. **Library mode** (`generate --library <lib.so> --language kotlin --out-dir ...`): Inspects exported metadata from the compiled `.so` using `goblin`. Couples codegen *after* `cargo build` for at least one ABI, and requires verifying that `strip = true` in `[profile.release]` does not interfere with metadata inspection (untested here).
  2. **Source-parsing mode** (`uniffi_parse_rs`, new in `v0.33.0`): `generate src:<crate> --language kotlin --out-dir ...` avoids building the `.so` first, but is brand-new and has constraints (e.g., `#[cfg]` / `#[cfg_attr]` cannot be aliased per [`uniffi_parse_rs/README.md`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_parse_rs/README.md)).
- **Host CLI provisioning**: `uniffi-bindgen` is not preinstalled on GitHub runners or developer machines. Either add a workspace bindgen binary crate (`cargo run --locked ...`, inflating compile time and dependencies such as `askama`, `goblin`, and `cargo_metadata` in [`uniffi_bindgen/Cargo.toml`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_bindgen/Cargo.toml)) or manage preinstalled binaries across Windows and Linux.
- **Formatting parity**: Pass `--no-format` to avoid requiring `ktfmt` on both Windows dev machines and Linux CI (`ubuntu-24.04`).
- **Incremental build and cache inputs/outputs** ([Gradle incremental build](https://docs.gradle.org/current/userguide/incremental_build.html), [Gradle build cache](https://docs.gradle.org/current/userguide/build_cache.html)):
  - Regardless of binding choice, `buildRust` currently lacks `outputs.cacheIf` / `@CacheableTask`, `PathSensitivity.RELATIVE` (for relocatable `--build-cache` hits across workspaces), and input properties for `ndkVersion`, `targets`, and `RUSTFLAGS`.
  - Adding `uniffi-bindgen` adds a second tracked output directory (generated `.kt` files) and additional inputs (`uniffi.toml`, global config, bindgen version/flags, and Rust sources if source-parsing mode is used, or one compiled `.so` if library mode is used).
  - Cross-platform parity: `ProcessBuilder` already handles Windows/Linux `.exe` resolution in `app/build.gradle.kts`, though CI only exercises `ubuntu-24.04` today.

---

## 4. Structured Errors & Maintenance

### Prerequisite independent of FFI choice

Neither `e621-api` nor `blep-api` captures HTTP response headers on failure today (`e621-api/src/client.rs:1064–1073`, `blep-api/src/client.rs:105–115`), and `android-bridge/src/lib.rs:113–145` discards numeric HTTP statuses. Per [RFC 9110 §10.2.3](https://httpwg.org/specs/rfc9110.html#field.retry-after), `Retry-After` may be either delay-seconds or an HTTP-date; Rust should parse and normalize it (e.g., to `retry_after_ms: Option<u64>`) before crossing the FFI boundary under **either** design.

### Typed errors and schema evolution

| Aspect | UniFFI `v0.33.0` | Structured JNI + `kotlinx.serialization` `1.13.0` |
| --- | --- | --- |
| Rich error carrying `status` & `retry_after_ms` | `#[derive(uniffi::Error)]` (non-flat) emits `sealed class ... : kotlin.Exception()` with typed `val` properties ([`errors.md`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/docs/manual/src/proc_macro/errors.md), [`ErrorTemplate.kt`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_bindgen/src/bindings/kotlin/templates/ErrorTemplate.kt)). | JSON error envelope decoded into `@Serializable` sealed error / exception carrying `code`, `httpStatus: Int?`, `retryAfterMs: Long?`, etc. |
| Standalone crate hygiene | Keeping Apache-2.0 `e621-api`/`blep-api` free of `uniffi` means `android-bridge` still defines & maps bridge error enums manually. | Same: `android-bridge` maps `e621_api::Error` / `blep_api::Error` to the bridge envelope while crates stay `uniffi`-free. |
| Wire compatibility / evolution | Positional `ByteBuffer` encoding (1-based `Int` discriminant + ordered fields; no field names, [`RecordTemplate.kt`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_bindgen/src/bindings/kotlin/templates/RecordTemplate.kt)). Safe only when Rust & Kotlin rebuild atomically together (guarded by `uniffiCheckApiChecksums`). | Named JSON fields with `ignoreUnknownKeys = true` / `@JsonIgnoreUnknownKeys` ([docs](https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-json/kotlinx.serialization.json/-json-builder/ignore-unknown-keys.html)), defaults, and `coerceInputValues = true` ([docs](https://kotlinlang.org/api/kotlinx.serialization/kotlinx-serialization-json/kotlinx.serialization.json/-json-builder/coerce-input-values.html)). |
| Reuse with Room / Backup storage | Generated records are not `@Serializable` in upstream `uniffi-rs` (requires mapping DTOs or Gobley's older fork). | Same `@Serializable` DTOs can be reused across network bridge, Room, and Backup JSON envelopes. |
| Per-call boilerplate & value | Eliminates manual DTO/enum marshaling once schema is stable; pays off most when targeting **multiple** foreign languages. | Requires hand-maintained bridge structs + Kotlin DTOs (small surface for Android-only built-in Sites), avoiding generated JNA/checksum code. |
| JNA call-status overhead | `v0.33.0` removed per-call `UniffiRustCallStatus` `Structure` allocation via thread-local `Memory` ([`Helpers.kt`](https://raw.githubusercontent.com/mozilla/uniffi-rs/v0.33.0/uniffi_bindgen/src/bindings/kotlin/templates/Helpers.kt)), though `RustBuffer` lifting still copies through `ByteBuffer`. | One `jstring` UTF-8 crossing per request/response plus `kotlinx.serialization` decode (per-call latency delta not benchmarked here). |

---

## Recommendation & Prototype Guidance for [Multi-Site Architecture and Rust Network Bridge Evolution](https://github.com/amibas/exyz/issues/67)

1. **Prefer evolving structured JNI + `kotlinx.serialization` 1.13.0** for Exyz's Android-only multi-Site bridge:
   - Keeps `buildRust` simple (no `uniffi-bindgen` binary, no AGP 9 generated-source wiring, no `ktfmt` drift, no `strip = true` metadata risk).
   - Avoids JNA AAR weight (~526 KiB uncompressed / ~294 KiB compressed for two ABIs), broad R8 keep rules, and `java_8_compatible` for `minSdk = 26`.
   - Sidesteps UniFFI `v0.33.0` async bugs ([#3009](https://github.com/mozilla/uniffi-rs/issues/3009), [#2953](https://github.com/mozilla/uniffi-rs/issues/2953)) and `async_compat` single-threaded fallback surprises.
   - Enables a single `@Serializable` schema strategy with `ignoreUnknownKeys` and `coerceInputValues`, and structured errors carrying `httpStatus` and normalized `retryAfterMs`.
2. **Treat async HTTP migration independently**: Moving `e621-api` / `blep-api` (or an additive async path) off `reqwest::blocking` is required for mid-flight request cancellation under *both* JNI and UniFFI.
3. **Revisit UniFFI only if** Exyz later targets a second foreign runtime (iOS/Swift, desktop/Python) **or** `uniffi-bindgen-kotlin-jni` exits experimental status with [#2953](https://github.com/mozilla/uniffi-rs/issues/2953) and [#3009](https://github.com/mozilla/uniffi-rs/issues/3009) resolved.
4. **Unmeasured items (optional prototype scope)**: Exact `libexyz_bridge.so` size delta, per-call JSON vs `RustBuffer` CPU/allocation cost, and end-to-end cancellation latency on a real device/emulator with async `reqwest` + `CancellationToken` were not measured here. A small throwaway prototype ticket can verify the structured-JNI + Tokio `CancellationToken` + `Retry-After` seam before locking the spec.
