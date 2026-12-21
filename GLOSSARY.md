# Exyz

An Android client for browsing, viewing, and downloading media from supported artwork sites.

## Language

### Media & Browsing

**Site**:
A supported artwork source platform (such as e621 or Blep) that scopes **Posts**, **Pools**, **Notes**, accounts, and downloads.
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
