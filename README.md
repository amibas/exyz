<p align="center">
  <img src="assets/icon.svg" width="112" alt="Exyz app icon">
</p>

<h1 align="center">Exyz</h1>

<p align="center">
  <b>Exyz</b> is an unofficial Android client for <a href="https://e621.net/">e621</a>, <a href="https://blep.art/">Blep</a>, and <a href="https://floofgens.net/">Floofgens</a>.<br>
  Kotlin and Jetpack Compose render a native Material 3 interface, while Rust handles API requests.
</p>

<p align="center">
  <a href="README.zh-CN.md">简体中文</a>
  ·
  <a href="#download">Download</a>
  ·
  <a href="#screenshots">Screenshots</a>
  ·
  <a href="#implemented-features">Features</a>
  ·
  <a href="#build-locally">Build</a>
  ·
  <a href="#roadmap">Roadmap</a>
  ·
  <a href="#licensing">License</a>
</p>

<p align="center">
  <a href="https://github.com/amibas/exyz/releases/latest"><img src="https://img.shields.io/github/v/release/amibas/exyz?label=Release&color=blue" alt="Latest release"></a>
  <a href="https://github.com/amibas/exyz/actions/workflows/android.yml"><img src="https://img.shields.io/github/actions/workflow/status/amibas/exyz/android.yml?label=CI" alt="CI status"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/amibas/exyz?color=green" alt="License"></a>
  <a href="#build-locally"><img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android" alt="Android 8.0+"></a>
</p>

## 📥 Download

Exyz requires Android 8.0 (API 26) or newer. Choose one APK from [Releases](https://github.com/amibas/exyz/releases/latest) and verify it with its matching `.sha256` file.

- For most Android phones and tablets, choose `Exyz-<tag>-arm64-v8a.apk`.
- For x86_64 devices and emulators, choose `Exyz-<tag>-x86_64.apk`.
- If unsure, choose `Exyz-<tag>.apk`. This universal APK supports both architectures and keeps the filename used by older in-app updaters.

You can browse, search by tag and bookmark posts without signing in.

**Switching sites:** Open the drawer and select **e621**, **Blep**, or **Floofgens** at the top. Each site has separate sign-in, bookmarks, downloads and content filters. Signed-in account preferences are synced with the selected site; guest settings remain on this device.

**Network access:** Exyz does not provide VPN, proxy, or any other network-circumvention service or functionality. Access to e621, Blep, and Floofgens depends on your network connection.

## Table of contents

**Using Exyz**

- [Download](#download)
- [Screenshots](#screenshots)
- [Implemented features](#implemented-features)

**Contributing**

- [Modules and projects used](#modules-and-projects-used)
- [Build locally](#build-locally)
- [GitHub Actions](#github-actions)
- [Roadmap](#roadmap)
- [Licensing](#licensing)
- [Acknowledgments](#acknowledgments)

## 📸 Screenshots

| Discover | Search | Popular |
|---|---|---|
| <img src="assets/screenshots/discover-en.png" width="240" alt="Discover page with a staggered artwork grid"> | <img src="assets/screenshots/search-en.png" width="240" alt="Search page with tag suggestions and the Android keyboard"> | <img src="assets/screenshots/popular-en.png" width="240" alt="Popular page with the daily chart and artwork rankings"> |

| Artwork details | Downloads | Settings |
|---|---|---|
| <img src="assets/screenshots/artwork-en.png" width="240" alt="Artwork details with video controls, post information, and a download button"> | <img src="assets/screenshots/downloads-en.png" width="240" alt="Downloads page with a grouped pool, a completed download, and overflow menus"> | <img src="assets/screenshots/settings-en.png" width="240" alt="Settings page with theme mode, color palette, and corner radius controls"> |

## ✨ Implemented features

### 🧭 Browsing and search

- Sort Discover by upload date, trending activity, score, or favorites, and browse the daily, weekly, and monthly charts in Popular.
- Browse, search, filter, and sort **Pools** across all three sites, with rich-text details, an ordered post grid, and one-tap pool downloads.
- Follow artists locally via **Subscriptions** for a deduplicated feed with a filter strip, `NEW` badges, and unread counts.
- Revisit recent artworks in **History** (up to 500 per site), filtered live against safe mode and blacklist rules.
- Switch galleries between masonry, grid, and list views with fixed columns, preview height, and per-page or global display settings.
- Search with tag suggestions, `order:`/`rating:` autocomplete, Advanced search, and saved queries.
- Reach every section from the drawer or wide-screen rail while keeping the compact 3-item bottom bar.

### 🎨 Artwork and reading

- View images, GIFs, videos, and comments, with category-grouped tags and long-press actions (lookup, search, exclude, subscribe).
- Vote on posts and comments, see and undo your vote, and quote, edit, or hide your own comments.
- Read **Image notes** and translations in details, the fullscreen viewer, and the pool reader, with zoom-aligned, tappable boxes.
- Swipe pools, jump to any page, and zoom; **reading progress** syncs across online reading, pool bookmarks, and offline downloads.
- Open parent/child posts or more work by the same artist, with inline switching on multi-artist collaborations.
- Scrub, skip, change speed, or loop videos, with playback position and speed preserved across fullscreen.

### 📥 Downloads and offline viewing

- Download a single artwork or a whole pool, resuming at your shared reading progress.
- Optionally save image notes on download (default on), stored in Room with zero `.notes.json` sidecar files.
- Search, filter, cancel, retry, and track downloads with real-time speed; deleting keeps files still used elsewhere.
- Downloads show numbered entries until your site's content filters are confirmed.
- View downloaded media offline and configure storage location, concurrency, Wi-Fi-only downloads, and notifications.

### 👤 Accounts and local data

- **Post Bookmarks** stay on-device while **Favorites** sync with the site; organize bookmarks into site-scoped folders.
- Sign in with a username and API key to sync preferences, and search favorites by tag, artist, or post ID.
- Browse user profiles with their uploads and public favorites, kept separate from artist galleries.
- Export and restore a versioned JSON **Backup** for all three sites, with optional passphrase-encrypted accounts.
- Backup v1 tracks each artist's read position and merges or replaces on restore.
- Settings live in DataStore, local data in Room 3, and credentials in `AndroidKeyStore`.

### 🖌️ Appearance and updates

- Pick a language, theme, palette, corner radius, and card/tag layout, with Android 12+ backdrop blur.
- Choose **e621 Hexagon**, **Blep Bloodlust**, or **Floofgens Minty** palettes (all light and dark).
- Set default image/video quality and fullscreen orientation.
- Check for updates in About or on startup.

> [!IMPORTANT]
> Tag display and the local safe-mode switch in Content preferences are saved separately for each site and shared by guests and accounts on that site. Upgrades retain your old settings for the last site you used; other sites start with safe mode on. If either the local or account switch is on, only safe-rated posts are shown. Ratings come from the site — follow its terms and local laws. Keep API keys out of logs, screenshots and issue reports.

## 🧩 Modules and projects used

| Module | Responsibilities and dependencies |
| --- | --- |
| [app](app/) | Native UI using [Kotlin](https://kotlinlang.org/), [Jetpack Compose](https://developer.android.com/compose) and [Material 3](https://developer.android.com/develop/ui/compose/designsystems/material3) (1.5). [Coil](https://coil-kt.github.io/coil/) loads images and GIFs; [Media3](https://developer.android.com/media/media3) plays videos. |
| [android-bridge](android-bridge/) | Uses [jni-rs](https://github.com/jni-rs/jni-rs) to pass Android requests to Rust and return JSON. |
| [e621-api](apis/e621-api/) | Standalone Rust client for [e621](https://e621.net/help/api) posts, uploads, edits, votes, flags, pools, notes, tags and relationships, comments, favorites, users and account settings. |
| [blep-api](apis/blep-api/) | Standalone Rust client for [Blep](https://blep.art/help/api) posts and details, calendar charts, tags and relationships, notes, pools, uploads, flags, comments, users and favorites. |
| [floofgens-api](apis/floofgens-api/) | Async Rust client for [Floofgens](https://floofgens.net/help/api) posts, tags, pools, notes, comments, favorites and account preferences. |

All three clients use [reqwest](https://github.com/seanmonstar/reqwest) and [rustls](https://github.com/rustls/rustls) for HTTPS, [Serde](https://serde.rs/) for JSON and [thiserror](https://github.com/dtolnay/thiserror) for errors. Run the blocking e621-api and blep-api clients on a worker thread. Floofgens-api supports asynchronous requests only.

## 🔨 Build locally

Site palettes are pre-generated. Regular builds do not require Bun. After changing the seed colors or tone assignments, run `bun tools/generate-site-palettes.mjs` to regenerate all three sites’ light and dark schemes with Material Color Utilities.

Install JDK 17 (or 21), the Android SDK with Platform and Build Tools, the NDK, stable Rust and rustup. Set `JAVA_HOME` and `ANDROID_HOME` and put Cargo on PATH. Pinned toolchain versions live in [`app/build.gradle.kts`](app/build.gradle.kts) and [`gradle/wrapper/gradle-wrapper.properties`](gradle/wrapper/gradle-wrapper.properties). The app targets Android SDK 37 and supports Android 8.0+ on ARM64 and x86_64.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew :app:assembleDebug
```

On Windows replace `./gradlew` with `.\gradlew.bat`. Gradle builds the Rust shared libraries automatically. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

Run `./gradlew :app:assembleDebug -PsplitApks=true` to generate two architecture-specific APKs and a universal APK in the same directory, all signed with the debug key.

### Verification

The second command calls public Blep endpoints without modifying any account. The Rust libraries alone do not require an Android SDK.

```sh
cargo test --locked -p e621-api -p blep-api -p floofgens-api
cargo test --locked -p blep-api --test client -- --ignored
./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:lintDebug
```

For focused JVM and device tests with PowerShell 7, see [verification](docs/verification.md).

## 🚀 GitHub Actions

Pull requests, `main` pushes, release tags, and manual [Android CI](.github/workflows/android.yml) runs check Rust formatting and tests, run JVM unit tests, Android test compilation, and Android lint, and build and verify a dual-ABI APK (using Gradle build cache and parallel workers; docs-only pull requests take a fast path that skips heavy builds). Download `Exyz-debug` from the run page for 14 days. Debug signing keys may differ between runs.

On code PRs and non-tag builds, `android-smoke` runs the Pool reading tests on an API 35 emulator using the APKs from the build job.

Before publishing, set `ANDROID_KEYSTORE_BASE64` (Base64-encoded keystore), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD` in **Settings → Secrets and variables → Actions**. Back up the keystore separately and never commit it. Push a version tag such as `v1.2.3` to run `:app:assembleRelease -PsplitApks=true` after verification. A separate job signs all three APKs with the same key and publishes them with individual SHA-256 checksums to GitHub Releases. All three share the same version code. Missing signing credentials stop publication.

## 🗺️ Roadmap

Work is tracked as [GitHub issues](https://github.com/amibas/exyz/issues). The directions below are the user-facing highlights.

### Tags and search

- [ ] Add tag translations and support searching in Chinese.
- [ ] Browse tags by category, explore aliases and implications, and add tags to a search or blacklist from tag details.
- [ ] Follow tags and enable new-post notifications for saved searches.

## ⚖️ Licensing

Licenses apply by module. They are not alternatives for the entire project.

- The Android client (`app/`), JNI bridge (`android-bridge/`) and other original project files without a separate license are licensed under [GNU GPL version 3 only](LICENSE) (`GPL-3.0-only`).
- The standalone Rust libraries [e621-api](apis/e621-api/LICENSE), [blep-api](apis/blep-api/LICENSE), and [floofgens-api](apis/floofgens-api/LICENSE) are each licensed under Apache License 2.0 (`Apache-2.0`). Using any library independently does not subject your project to the app’s GPL terms.

Third-party dependencies and tools retain their own licenses. These licenses do not cover artwork hosted on the sites.

## 🙏 Acknowledgments

Thank you to the maintainers and communities of [e621](https://e621.net/), [Blep](https://blep.art/), and [Floofgens](https://floofgens.net/). Their public APIs and documentation made our standalone Rust clients possible. We also thank the artists who share their work and the contributors who add tags and source information.

Exyz is an independent, unofficial project and does not represent e621, Blep, or Floofgens. Copyright in the artwork remains with the respective rights holders.
