<p align="center">
  <img src="assets/icon.svg" width="112" alt="Exyz app icon">
</p>

# Exyz

[简体中文](README.zh-CN.md) · **English**

Exyz is an unofficial Android client for e621. Kotlin and Jetpack Compose render the native Material 3 interface, which defaults to the e621 Hexagon dark palette, while Rust handles API requests. You can browse, search by tag and bookmark posts without signing in.

**Current scope:** The Android app connects to e621. A standalone [blep-api](blep-api/) library is available in this repository, but the app does not yet offer a site switcher.

**Network access:** Exyz does not provide VPN, proxy, or any other network-circumvention service or functionality. Access to e621 and Blep depends on your network connection.

## Screenshots

| Discover | Search | Popular |
|---|---|---|
| <img src="assets/screenshots/discover-en.png" width="240" alt="Discover page with a staggered artwork grid"> | <img src="assets/screenshots/search-en.png" width="240" alt="Search page with tag suggestions and the Android keyboard"> | <img src="assets/screenshots/popular-en.png" width="240" alt="Popular page with the daily chart and artwork rankings"> |

| Artwork details | Downloads | Settings |
|---|---|---|
| <img src="assets/screenshots/artwork-en.png" width="240" alt="Artwork details with video controls, post information, and a download button"> | <img src="assets/screenshots/downloads-en.png" width="240" alt="Downloads page with a grouped pool, a completed download, and overflow menus"> | <img src="assets/screenshots/settings-en.png" width="240" alt="Settings page with theme mode, color palette, and corner radius controls"> |

## Implemented features

### Browsing and search

- Sort Discover by upload date, trending activity, score, or favorite count. Browse the official daily, weekly, and monthly charts in Popular, including past dates.
- Switch galleries between masonry, aligned grid, and list views. Set a fixed column count and preview height, choose a thumbnail title (post ID, artist, or hidden) and which artwork details to show, including the score, bookmark and favorite buttons, and optionally animate GIFs. Choose pages or infinite scrolling and set the request size for Discover, Search, and Favorites. Each gallery page can follow the global display settings or keep its own.
- Search with tag suggestions and autocomplete for filters such as `order:` and `rating:`. Use Advanced search to filter by sort order, upload date, file type, and more. Save frequently used queries to run again later.
- Open Bookmarks, Favorites, Downloads, and Settings from the drawer. Pull down to refresh, or use the floating menu to refresh or jump to the top. The bottom bar hides as you scroll down the artwork grid.

### Artwork and reading

- View images, GIFs, videos, and comments in artwork details. Tags are grouped by category, and long groups are collapsed by default. Long-press a tag to look up its meaning, add it to a search, or exclude it.
- Swipe through pools in site order, jump to the first or last page, or zoom in on the current image. Open parent or child posts or browse more work by the same artist from artwork details.
- Scrub through videos, skip forward or back, change playback speed, or loop playback. Playback position and speed carry over when entering or leaving fullscreen.

### Downloads and offline viewing

- Download the original file for a single artwork or download all visible posts in a pool. Each pool appears as one entry in Downloads; tap it to open the reader.
- Track progress and real-time speed, cancel tasks, or retry failed downloads. Tap an individual entry for artwork details. Tap its overflow button or long-press it to view a downloaded image, open the file in another app, or delete the download.
- View media from its downloaded file, with video thumbnails generated offline. Set the concurrent download limit, Wi-Fi-only downloads, completion notifications, and the save location (`Exyz` under Download, Pictures, or Movies).

### Accounts and local data

- Starred bookmarks stay on your device; heart favorites sync with e621. Sign in with your e621 username and API key to edit your profile, blacklist, and post or comment preferences. Guest filters stay on the device.
- Preferences DataStore holds settings, and Room 3 holds bookmarks and download records. Existing data migrates automatically during upgrades, and sign-in credentials are stored separately with encryption.

### Appearance and updates

- Choose English or Simplified Chinese, follow the system theme or select light or dark mode, switch palettes, adjust the global corner radius, and configure card shortcuts and tag layout. Android 12+ supports bottom bar backdrop blur.
- Set the default image and video quality and the default fullscreen orientation.
- Check for updates in About or enable startup checks in Settings. When an update is available, open its GitHub Release page to download it.

Safe-only browsing is enabled by default. If either the device or account requires safe mode, only safe-rated posts are shown. Ratings come from the site. Follow its terms and local laws. Keep API keys out of logs, screenshots and issue reports.

## Modules and projects used

| Module | Responsibilities and dependencies |
| --- | --- |
| [app](app/) | Native UI using [Kotlin](https://kotlinlang.org/), [Jetpack Compose](https://developer.android.com/compose) and [Material 3](https://developer.android.com/develop/ui/compose/designsystems/material3) (1.5). [Coil](https://coil-kt.github.io/coil/) loads images and GIFs; [Media3](https://developer.android.com/media/media3) plays videos. |
| [android-bridge](android-bridge/) | Uses [jni-rs](https://github.com/jni-rs/jni-rs) to pass Android requests to Rust and return JSON. |
| [e621-api](e621-api/) | Standalone Rust client for [e621](https://e621.net/help/api) posts, uploads, edits, votes, flags, pools, notes, tags and relationships, comments, favorites, users and account settings. |
| [blep-api](blep-api/) | Standalone Rust client for [Blep](https://blep.art/help/api) posts and details, calendar charts, tags and relationships, notes, pools, uploads, flags, comments, users and favorites. |

Both clients use [reqwest](https://github.com/seanmonstar/reqwest) and [rustls](https://github.com/rustls/rustls) for HTTPS, [Serde](https://serde.rs/) for JSON and [thiserror](https://github.com/dtolnay/thiserror) for errors. Both are blocking clients; run them on a worker thread.

## Build locally

Install JDK 17, Android SDK Platform 37.0, Build Tools 36.0.0, NDK 27.2.12479018, stable Rust and rustup. The project uses Gradle 9.9.4, Android Gradle Plugin 9.5.3 and built-in Kotlin support. Set `JAVA_HOME` and `ANDROID_HOME` and put Cargo on PATH. The app supports Android 8.0+ on ARM64 and x86_64.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew :app:assembleDebug
```

On Windows replace `./gradlew` with `.\gradlew.bat`. Gradle builds the Rust shared libraries automatically. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### Verification

The second command calls public Blep endpoints without modifying any account. The Rust libraries alone do not require an Android SDK.

```sh
cargo test --locked -p e621-api -p blep-api
cargo test --locked -p blep-api --test client -- --ignored
./gradlew :app:lintDebug
```

## GitHub Actions

Branch pushes, pull requests and manual [Android CI](.github/workflows/android.yml) runs check Rust formatting and tests, run Android lint, and build and verify a dual-ABI APK. Download `Exyz-debug` from the run page for 14 days. Debug signing keys may differ between runs.

Before publishing, set `ANDROID_KEYSTORE_BASE64` (Base64-encoded keystore), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD` in **Settings → Secrets and variables → Actions**. Back up the keystore separately and never commit it. Push a version tag such as `v1.2.3` to sign the release APK in a separate job and publish it with its SHA-256 checksum to GitHub Releases. Missing signing credentials stop publication.

## Roadmap

- [ ] Add tag translations.
- [ ] Add artist subscriptions so users can follow specific artists and browse their new works in one place.
- [ ] Adapt page layouts for tablets and other large-screen devices.
- [ ] Define a common site adapter with capabilities for charts, authentication and editable preferences.
- [ ] Add an Android site selector and isolate credentials, filters and caches by site and account. Manage bookmarks separately for each site and keep existing e621 bookmarks on e621.
- [ ] Add regression coverage for cancelling requests during site switches, account changes and posts with identical IDs on different sites.

## Licensing

Licenses apply by module. They are not alternatives for the entire project.

- The Android client (`app/`), JNI bridge (`android-bridge/`) and other original project files without a separate license are licensed under [GNU GPL version 3 only](LICENSE) (`GPL-3.0-only`).
- The standalone Rust libraries [e621-api](e621-api/LICENSE) and [blep-api](blep-api/LICENSE) are each licensed under Apache License 2.0 (`Apache-2.0`). Using either library independently does not subject your project to the app’s GPL terms.

Third-party dependencies and tools retain their own licenses. These licenses do not cover artwork hosted on the sites.

## Acknowledgments

Thank you to the maintainers and communities of [e621](https://e621.net/) and [Blep](https://blep.art/). Their public APIs and documentation made our standalone Rust clients possible. We also thank the artists who share their work and the contributors who add tags and source information.

Exyz is an independent, unofficial project and does not represent e621 or Blep. Copyright in the artwork remains with the respective rights holders.
