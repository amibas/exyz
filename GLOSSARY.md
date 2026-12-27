# Exyz

An Android client for browsing, viewing, and downloading media from supported artwork sites.

## Language

### Media & Browsing

**Site**:
A supported artwork source platform (such as e621, Blep, or Floofgens) that scopes **Posts**, **Pools**, **Notes**, accounts, and downloads.
_Avoid_: Source, server, backend

**Post**:
A single image or video entry on a **Site**, identified by its **Site** and numeric ID, available in distinct quality tiers (`preview`, `sample`, `original`).
_Avoid_: Item, file, picture

**Pool**:
An ordered collection of **Posts** on a **Site** categorized as either a series or a collection.
_Avoid_: Album, folder

**Note**:
A rectangular text annotation anchored to original-image pixel coordinates on a **Post**, used for translations or commentary.
_Avoid_: Annotation, tooltip, caption, bubble

**Artist Subscription**:
A local, **Site**-scoped follow of an artist tag used to collect that artist's recent **Posts** in one feed, independent of uploader accounts, bookmarks, or site favorites.
_Avoid_: Follow, watchlist, favorite artist, uploader follow

### Local Library & Reading

**Post Bookmark**:
A local, **Site**-scoped saved **Post** stored on-device, independent of site favorites, optionally assigned to one **Bookmark Folder**.
_Avoid_: Favorite, star, saved post

**Bookmark Folder**:
A local, **Site**-scoped named group holding zero or more **Post Bookmarks**, where each **Post Bookmark** belongs to at most one folder.
_Avoid_: Tag, label, collection, album

**Pool Bookmark**:
A local, **Site**-scoped saved **Pool** stored on-device, separate from **Post Bookmarks**.
_Avoid_: Saved pool, favorite pool, reading list

**Reading Progress**:
The last viewed **Post** position within a **Pool** on a **Site**, shared across online and offline reading.
_Avoid_: Checkpoint, read state, resume marker

**Browsing History**:
A local, **Site**-scoped chronological record of **Posts** opened by the user.
_Avoid_: Visit log, watch history, search history

**Backup**:
A portable, versioned snapshot of on-device user data across all **Sites**—excluding downloaded media and caches—that may carry passphrase-encrypted **Site** credentials for cross-device migration.
_Avoid_: Sync, export archive, cloud backup

### App Updates

**Release**:
A published stable version of Exyz carrying its version identifier, publish date, changelog, and installable package.
_Avoid_: Build, draft, prerelease, beta

**App Update**:
A newer **Release** offered to replace the currently installed version of Exyz, which the user may apply, defer, or skip on a device.
_Avoid_: Patch, hot update, auto-update
