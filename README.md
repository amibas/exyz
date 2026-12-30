<p align="center">
  <img src="assets/icon.svg" width="112" alt="Exyz app icon">
</p>

# Exyz

[简体中文](README.zh-CN.md) · **English**

Exyz is an unofficial Android client for e621, Blep, and Floofgens. Kotlin and Jetpack Compose render the native Material 3 interface, which defaults to the e621 Hexagon dark palette, while Rust handles API requests. You can browse, search by tag and bookmark posts without signing in.

**Switching sites:** Open the drawer and select **e621**, **Blep**, or **Floofgens** at the top. Each site has separate sign-in, bookmarks, downloads and content filters. Signed-in account preferences are synced with the selected site; guest settings remain on this device.

**Network access:** Exyz does not provide VPN, proxy, or any other network-circumvention service or functionality. Access to e621, Blep, and Floofgens depends on your network connection.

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
- Browse and search **Pools** across e621, Blep, and Floofgens by name or description, filter by series or collection, sort by update time, post count, creation date, or name, and preview content-filtered covers. Open a pool detail screen for its rich-text description, ordered post grid, **Continue reading / Start reading** action, and **Download pool**.
- Follow artists locally without signing in via **Subscriptions** (drawer and wide-screen rail). Subscribe from artwork details, long-press an artist tag, or manage subscriptions with artist-category autocomplete. Browse an aggregated deduplicated feed with a per-artist filter strip, `NEW` badges, and unread counts.
- Revisit recently opened artworks in **History** (drawer and wide-screen rail, capped at 500 posts per site, recording artwork detail opens only). Entries are filtered dynamically against active safe mode and blacklist rules without deleting hidden rows; pause/resume recording, delete individual items, or clear history from History or **Settings → General**.
- Switch galleries (Discover, Search, Popular, Bookmarks, Favorites, Subscriptions, and History) between masonry, aligned grid, and list views. Set a fixed column count and preview height, choose a thumbnail title (post ID, artist, or hidden) and which artwork details to show, including score, bookmark and favorite buttons, and optionally animate GIFs. Each gallery page can follow global display settings or keep its own.
- Search with tag suggestions and autocomplete for filters such as `order:` and `rating:`. Use Advanced search to filter by sort order, upload date, file type, and more. Save frequently used queries to run again later.
- Open Pools, Subscriptions, Bookmarks, History, Favorites, Downloads, and Settings from the drawer or wide-screen navigation rail while keeping the compact 3-item bottom bar. Pull down to refresh, or use the floating menu to refresh or jump to the top.

### Artwork and reading

- View images, GIFs, videos, and comments in artwork details. Tags are grouped by category, and long groups are collapsed by default. Long-press a tag to look up its meaning, add it to a search, exclude it, or subscribe to an artist.
- Read community **Image notes** and translations in artwork details, the fullscreen image viewer, and the pool reader. Note boxes stay aligned while zooming and panning; tap any box to open the reading card with formatted markup (`<tn>` translator notes, inline styles, HTML entities), copy text, step prev/next, retry on load failure, and toggle note visibility globally.
- Swipe through pools in site order, jump to the first or last page, or zoom in on the current image. **Reading progress** is recorded automatically per `(Site, poolId)` across online reading, pool bookmarks, and offline downloads, showing **Continue reading (N/M)** with safe fallback when a saved page is hidden or removed.
- Open parent or child posts or browse more work by the same artist from artwork details, with inline switching on multi-artist collaborations.
- Scrub through videos, skip forward or back, change playback speed, or loop playback. Playback position and speed carry over when entering or leaving fullscreen.

### Downloads and offline viewing

- Download the original file for a single artwork or download all visible posts in a pool. Each pool appears as one entry in Downloads; tap it to resume at your shared reading progress (or jump directly to a match while filtering).
- Optionally **Save image notes on download** (enabled by default): notes and original image dimensions are fetched non-blockingly and stored in Room with zero `.notes.json` sidecar files, keeping exported and shared media clean. Offline notes render with zoom/pan alignment in both the Downloads image viewer and offline pool reader, serve as fallback when live note fetches fail on downloaded posts, and can be manually refreshed or backfilled for legacy downloads.
- Search downloads by filename, artist, tag, pool name or ID. Filter by status, media or grouping. Track progress and real-time speed, cancel tasks, or retry failed downloads. Deleting a download keeps files and offline notes still used by another download.
- Until your site’s content filters are confirmed, Downloads shows numbered entries and their status. You can cancel or delete entries. Eligible media, search, sharing and export return when your filters are available.
- View media from its downloaded file, with video thumbnails generated offline. New installs default to app-private storage (with export/share to public folders), and you can switch save locations (`Exyz` under Download, Pictures, or Movies), concurrent download limits, Wi-Fi-only downloads, and completion notifications.

### Accounts and local data

- **Post Bookmarks** stay on your device; heart **Favorites** sync with the selected site. Single-tap the bookmark star to save directly to **Uncategorized**, or long-press the star to assign a site-scoped **Bookmark Folder**. Bookmarks includes a top **Posts / Pools** switcher: the **Posts** tab provides an `All / Uncategorized / <folders>` filter strip, folder CRUD (deleting a folder returns bookmarks to Uncategorized), and single or batch moving; the **Pools** tab renders offline-capable **Pool Bookmarks** with reading progress and one-tap **Continue / Start reading**.
- Sign in with each site’s username and API key to sync supported profile, blacklist, safe-mode and comment preferences. Guest settings stay on the device. Search all online favorites by tag, artist tag or post ID (such as `#12345`), filter by file type or rating, and change sort order.
- Export and restore a single versioned JSON **Backup** covering all three sites (`e621`, `blep`, and `floofgens`) under **Settings → General → Backup & Restore** using Android’s system file picker (SAF, no broad storage permissions). Backups include settings, saved searches, guest preferences/blacklists, post bookmarks, bookmark folders, pool bookmarks, reading progress, artist subscriptions, optional browsing history, and optional signed-in accounts while excluding downloaded media, download records, recent searches, and offline notes. Including accounts requires a confirmed passphrase and encrypts the entire payload with PBKDF2-HMAC-SHA256 + AES-256-GCM; imports let you preview and clear the loaded backup, support **Merge (default)** and **Replace**, report per-site partial results with only verified changes applied, safely skip already-completed work on in-process retry, prompt again if restore impact changes (or ask you to re-open the backup after process death), re-seal credentials into `AndroidKeyStore`, and refresh live UI state immediately.
- Backup v1 keeps each artist’s starting point and individual read Posts above it. Merge combines reads for the same Site and artist. Replace uses the file’s records. Omitted Sites and categories keep their local data. Older versions only recognize the starting point, so some read Posts may appear new again and a new export from those versions loses the individual reads.
- Preferences DataStore holds settings, and Room 3 holds post bookmarks, bookmark folders, pool bookmarks, reading progress, artist subscriptions, browsing history, download records, and offline notes. Existing data migrates automatically during upgrades, and sign-in credentials are stored separately with `AndroidKeyStore` encryption.

### Appearance and updates

- Choose English or Simplified Chinese, follow the system theme or select light or dark mode, switch palettes, adjust the global corner radius, and configure card shortcuts and tag layout. Android 12+ supports bottom bar backdrop blur.
- Choose **e621 Hexagon** (blue and gold), **Blep Bloodlust** (charcoal and gold), or **Floofgens Minty** (mint and gold) under **Settings → Appearance → Theme palette**. All three support light and dark mode. Switching sites keeps your chosen palette.
- Set the default image and video quality and the default fullscreen orientation.
- Check for updates in About or enable startup checks in Settings. When an update is available, open its GitHub Release page to download it.

Tag display and the local safe-mode switch in Content preferences are saved separately for each site and shared by guests and accounts on that site. Upgrades retain your old settings for the last site you used. Other sites start with safe mode on. If either the local or account switch is on, only safe-rated posts are shown. Ratings come from the site. Follow its terms and local laws. Keep API keys out of logs, screenshots and issue reports.

## Modules and projects used

| Module | Responsibilities and dependencies |
| --- | --- |
| [app](app/) | Native UI using [Kotlin](https://kotlinlang.org/), [Jetpack Compose](https://developer.android.com/compose) and [Material 3](https://developer.android.com/develop/ui/compose/designsystems/material3) (1.5). [Coil](https://coil-kt.github.io/coil/) loads images and GIFs; [Media3](https://developer.android.com/media/media3) plays videos. |
| [android-bridge](android-bridge/) | Uses [jni-rs](https://github.com/jni-rs/jni-rs) to pass Android requests to Rust and return JSON. |
| [e621-api](apis/e621-api/) | Standalone Rust client for [e621](https://e621.net/help/api) posts, uploads, edits, votes, flags, pools, notes, tags and relationships, comments, favorites, users and account settings. |
| [blep-api](apis/blep-api/) | Standalone Rust client for [Blep](https://blep.art/help/api) posts and details, calendar charts, tags and relationships, notes, pools, uploads, flags, comments, users and favorites. |
| [floofgens-api](apis/floofgens-api/) | Async Rust client for [Floofgens](https://floofgens.net/help/api) posts, tags, pools, notes, comments, favorites and account preferences. |

All three clients use [reqwest](https://github.com/seanmonstar/reqwest) and [rustls](https://github.com/rustls/rustls) for HTTPS, [Serde](https://serde.rs/) for JSON and [thiserror](https://github.com/dtolnay/thiserror) for errors. Run the blocking e621-api and blep-api clients on a worker thread. Floofgens-api supports asynchronous requests only.

## Build locally

Site palettes are pre-generated. Regular builds do not require Bun. After changing the seed colors or tone assignments, run `bun tools/generate-site-palettes.mjs` to regenerate all three sites’ light and dark schemes with Material Color Utilities.

Install JDK 17 (or 21), Android SDK Platform 37.1, Build Tools 36.0.0, NDK 27.2.12479018, stable Rust and rustup. The project uses Gradle 9.9.4, Android Gradle Plugin 9.5.3 and built-in Kotlin support, targeting Android SDK 37 (`compileSdk 37.1`). Set `JAVA_HOME` and `ANDROID_HOME` and put Cargo on PATH. The app supports Android 8.0+ on ARM64 and x86_64.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
./gradlew :app:assembleDebug
```

On Windows replace `./gradlew` with `.\gradlew.bat`. Gradle builds the Rust shared libraries automatically. The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### Verification

The second command calls public Blep endpoints without modifying any account. The Rust libraries alone do not require an Android SDK.

```sh
cargo test --locked -p e621-api -p blep-api -p floofgens-api
cargo test --locked -p blep-api --test client -- --ignored
./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin :app:lintDebug
```

For focused JVM and device tests with PowerShell 7, see [verification](docs/verification.md).

## GitHub Actions

Pull requests, `main` pushes, release tags, and manual [Android CI](.github/workflows/android.yml) runs check Rust formatting and tests, run JVM unit tests, Android test compilation, and Android lint, and build and verify a dual-ABI APK (using Gradle build cache and parallel workers; docs-only pull requests take a fast path that skips heavy builds). Download `Exyz-debug` from the run page for 14 days. Debug signing keys may differ between runs.

On code PRs and non-tag builds, `android-smoke` runs the Pool reading tests on an API 35 emulator using the APKs from the build job.

Before publishing, set `ANDROID_KEYSTORE_BASE64` (Base64-encoded keystore), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD` in **Settings → Secrets and variables → Actions**. Back up the keystore separately and never commit it. Push a version tag such as `v1.2.3` to build the unsigned release APK alongside verification in one Gradle pass, then sign and publish it with its SHA-256 checksum to GitHub Releases in a separate job. Missing signing credentials stop publication.

## Roadmap

### Users and community

- [ ] Browse user profiles, uploads and public favorites. Keep artist galleries separate from uploader profiles.
- [ ] Vote on posts and comments, see your current vote and undo it.
- [ ] Quote comments in replies and edit or hide your own comments.

### Tags and search

- [ ] Add tag translations and support searching in Chinese.
- [ ] Browse tags by category, explore aliases and implications, and add tags to a search or blacklist from tag details.
- [ ] Follow tags and enable new-post notifications for saved searches.

## Licensing

Licenses apply by module. They are not alternatives for the entire project.

- The Android client (`app/`), JNI bridge (`android-bridge/`) and other original project files without a separate license are licensed under [GNU GPL version 3 only](LICENSE) (`GPL-3.0-only`).
- The standalone Rust libraries [e621-api](apis/e621-api/LICENSE), [blep-api](apis/blep-api/LICENSE), and [floofgens-api](apis/floofgens-api/LICENSE) are each licensed under Apache License 2.0 (`Apache-2.0`). Using any library independently does not subject your project to the app’s GPL terms.

Third-party dependencies and tools retain their own licenses. These licenses do not cover artwork hosted on the sites.

## Acknowledgments

Thank you to the maintainers and communities of [e621](https://e621.net/), [Blep](https://blep.art/), and [Floofgens](https://floofgens.net/). Their public APIs and documentation made our standalone Rust clients possible. We also thank the artists who share their work and the contributors who add tags and source information.

Exyz is an independent, unofficial project and does not represent e621, Blep, or Floofgens. Copyright in the artwork remains with the respective rights holders.
