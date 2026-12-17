<p align="center">
  <img src="assets/icon.svg" width="112" alt="Exyz app icon">
</p>

# Exyz

[简体中文](README.md) · **English**

Exyz is an unofficial Android client for e621. Kotlin and Jetpack Compose render the native Material 3 interface, which defaults to the e621 Hexagon dark palette, while Rust handles API requests. You can browse, search by tag and bookmark posts without signing in.

**Current scope:** The Android app connects to e621. A standalone [blep-api](blep-api/) library is available in this repository, but the app does not yet offer a site switcher.

## Screenshots

| Discover | Search | Popular |
|---|---|---|
| <img src="assets/screenshots/discover-en.png" width="240" alt="Discover page with a staggered artwork grid"> | <img src="assets/screenshots/search-en.png" width="240" alt="Search page with tag suggestions and the Android keyboard"> | <img src="assets/screenshots/popular-en.png" width="240" alt="Popular page with the daily chart and artwork rankings"> |

## Using the app

- **Navigation and UI**: The left drawer provides Discover, Search, Popular, Bookmarks, Favorites and Settings. Navigation is hidden in Settings and fullscreen video, and the bottom bar hides when scrolling down through the grid.
- **Theme and appearance**: Dark mode is the default with the e621 Hexagon palette. Light mode offers Aurora Iris and Peach Bloom and omits e621 Hexagon. Android 12+ can enable bottom bar backdrop blur in Settings; opaque is the default.
- **Refresh and quick actions**: Pull down at the top of a list to refresh. After scrolling down, a floating button appears at the bottom right and expands to reveal Back to top and Refresh.
- **Discover and Popular**: Browse by date, heat, score or favorite count in Discover. Popular shows the official daily, weekly and monthly charts, including previous dates.
- **Search**: Combine tags in the Search tab. The search field suggests tags and filter metatags such as `order:` and `rating:`. Use Advanced search to set the sort order, upload date, file type, and other filters. Tap the star or swipe left to open the right-hand drawer and save the current query on your device. Tap a saved query to run it again.
- **Post details**: View full-size images, GIFs and videos. Collapse tag groups, open tag definitions or refine your search. Navigation is hidden during fullscreen video. Downloads save the original file only.
- **Downloads**: The Downloads page in the left drawer lists active, queued, completed and failed downloads with cancel, retry, open and delete actions. Downloaded artwork uses the local file instead of fetching media from the server. Settings control the concurrent download limit, save location (`Exyz` under Download, Pictures or Movies), Wi-Fi-only downloads and completion notifications.
- **Bookmarks and favorites**: Stars are local to your device. Hearts sync with e621. Tap the avatar in the drawer to sign in with your e621 username and API key. Do not enter your password or a key from another site.
- **Settings**: Choose English or Simplified Chinese, system/light/dark mode, theme palette, bottom bar blur, card shortcuts, tag layout, default image and video quality, and the default fullscreen orientation. Guest filters stay on the device. Signed-in users can edit their profile, blacklist, post and comment preferences. Saving account changes updates e621.
- **Pools and related artwork**: Open parent and child posts from the detail page, or open the pool reader and swipe through posts in site order. Posts with neither connection can show more work from the artist.
- **App updates**: Check for updates in About or enable startup checks in Settings. If a new version is available, tap Download update to open its GitHub Release page.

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

- [x] Native e621 browsing, search, media playback, bookmarks, favorites and comments.
- [x] Standalone Rust clients for e621 and Blep.
- [x] Improve search.
- [ ] Add tag translations.
- [x] Check for updates and open the download page on GitHub Releases.
- [x] Add a global interface corner-radius scale.
- [x] Unify settings in Preferences DataStore and migrate bookmarks and downloads to Room 3 with legacy data migration.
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
