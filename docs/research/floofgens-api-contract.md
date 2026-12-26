# Research: Floofgens Live API Contract, Auth, Endpoints, Rate Limits, and Branding

- **Ticket**: [Research Floofgens live API contract, auth, endpoints, rate limits, and branding](https://github.com/amibas/exyz/issues/102)
- **Date**: 2026-12-26 (UTC) / 2026-12-27 (UTC+8)
- **Target service**: `https://floofgens.net` (successor to e6AI; operated by Bordssalt, Gothenburg, Sweden)
- **Primary source repository**: [`DRLaDRLa/floofgens`](https://github.com/DRLaDRLa/floofgens) (`master` @ `2ce7ad3e052b`, committed `2026-12-26T03:43:38Z`, license `BSD-2-Clause`, *"an independent fork of Glutamate"*)
- **Exyz baselines compared**: `android-bridge/src/adapter.rs`, `android-bridge/src/wire.rs`, `android-bridge/src/e621.rs`, `android-bridge/src/blep.rs`, `app/src/main/java/net/exyz/app/model/Site.kt`, `app/src/main/java/net/exyz/app/model/SearchDialect.kt`, `tools/generate-site-palettes.mjs`
- **Probe method**: Strictly read-only HTTP `GET`/`HEAD` requests with `User-Agent: Exyz/0.14.0 (API research)`, small limits, ≥1 s spacing (CF edge PoP: `NRT`). No Cloudflare challenge or anti-bot gate was bypassed.

---

## Executive Summary

1. **Public `.json` API endpoints are directly accessible** (`200 OK` from Rails / edge cache), whereas **all HTML pages** (`/`, `/help/api`, `/help/cheatsheet`, `/terms_of_use`, `/static/privacy`, `/static/theme`, `/static/site_map`, `/static/takedown`), plus `/robots.txt`, `/.well-known/security.txt`, and `/openapi.yaml`, return **`403 Forbidden` with a Cloudflare managed challenge** (`Cf-Mitigated: challenge`).
2. **Official docs are readable as JSON via `/wiki_pages/floof:<name>.json`**, bypassing HTML pages cleanly for research. However, **`floof:api` is outdated**: it still documents the legacy v1 post payload (`file.url`, `tags: { general: [...] }`), whereas the live API defaults to the **Glutamate v2 `PostBlueprint` schema** (top-level JSON array, `files.{meta,original,preview,sample,video}`, `stats`, `has`, flat `tags` array; categorized tags with `?mode=extended`). Legacy format requires `?v1=true`, which source code marks *"until it is removed"*.
3. **No safe-only mirror host exists.** Safe mode is controlled by `tags=rating:s`, the **`safe_mode=true`** query parameter (honored server-side on both `/posts.json` and `/popular.json`), or authenticated `User#enable_safe_mode`.
4. **Public media CDN is `https://static1.floofgens.net`** (`200 OK` on `HEAD` with/without `Referer` and even empty `User-Agent`). `static1.yepurd.com` appears in the CSP header but is gated by **Cloudflare Access** (`floofgens-staff.cloudflareaccess.com`) — it is internal/staff-only, not a public CDN.
5. **Default visual theme collides 1:1 with Blep.** Floofgens's default `Theme.Main` is `bloodlust` (`#000000`, `#222222`, `#333333`, `#ffee95`, `#f68b00`, `#e8c446`, `#cbb295`, `#427982`, `#e45f5f`, `#3e9e49`), which is the exact seed set Exyz currently uses for `Blep` in `tools/generate-site-palettes.mjs`.
6. **Three sharp compatibility traps** relative to `e621-api` / `blep-api`:
   - `GET /posts/:id/comments.json` returns **`{"html":"<article ...>"}`** (HTML inside JSON), not a comment array. Clients must use `GET /comments.json?group_by=comment&search[post_id]=<id>&limit=10`.
   - `GET /tags/autocomplete.json` rejects queries shorter than **3 characters** (or containing `*` / `category`) with `400 {"error":"bad request"}`, and caps results at **10** (ignoring `limit=20`).
   - `GET /explore/posts/popular.json` is a `301` redirect to **`/popular.json`**, and `/popular.json` **ignores `tags=rating:s`** (must pass **`safe_mode=true`** or filter client-side).

---

## 1. Origin, Mirrors, Media CDN & Cloudflare Behavior

| Aspect | Observed / Documented Fact | Source |
| --- | --- | --- |
| **Canonical HTTPS origin** | `https://floofgens.net` (explicitly listed as the sole official web origin; *"Any other sites not listed above should be seen as unofficial."*) | `GET /wiki_pages/floof:about.json` (`updated_at: 2026-12-16T13:44:37.169-05:00`) |
| **Safe-only mirror host** | **None.** No e926-equivalent domain exists. Safe filtering uses `tags=rating:s` (`/posts.json`), `safe_mode=true` (sets `CurrentUser.safe_mode = true` in `SessionLoader#set_safe_mode` for `/posts.json` and `/popular.json`), or account `enable_safe_mode`. | `floof:about`; `SessionLoader#set_safe_mode` (`app/logical/session_loader.rb:420-423`); live probes below |
| **Public media CDN** | `https://static1.floofgens.net` | Live `/posts.json` URLs; CSP header |
| **Secondary CSP host (`static1.yepurd.com`)** | Appears in `img-src`/`media-src`/`connect-src`, **NOT** usable publicly: `HEAD https://static1.yepurd.com/` returns `302 Found` → `https://floofgens-staff.cloudflareaccess.com/cdn-cgi/access/login/...` with `Www-Authenticate: Cloudflare-Access`. | Live `HEAD https://static1.yepurd.com/` |
| **CDN headers (`Referer`, `User-Agent`)** | Preview `.webp` (`16552B`, `image/webp`), sample `_720p.mp4` (`2024020B`, `video/mp4`), and original `.png` (`736944B`, `image/png`) all returned `200 OK` with `Accept-Ranges: bytes`, `Cache-Control: public, max-age=14400, stale-while-revalidate=30`, `Server: cloudflare`. Preview returned `200 OK` both **without `Referer`** and **with empty `User-Agent`**. | Live `HEAD https://static1.floofgens.net/data/...` |
| **Age-verification assets in CSP** | `content-security-policy` references `https://assets.freespeechcoalition.com` and `api.freespeechcoalition.com`. Did **not** gate any public `.json` API response from `NRT` edge. | Live response headers on `/posts.json` |
| **Cloudflare challenge on HTML/docs** | `403 Forbidden`, `Content-Type: text/html; charset=UTF-8`, `Cf-Mitigated: challenge`, `Server: cloudflare`, `<title>Just a moment...</title>` on: `/`, `/help/api`, `/help/cheatsheet`, `/terms_of_use`, `/static/privacy`, `/static/theme`, `/static/site_map`, `/static/takedown`, `/robots.txt`, `/.well-known/security.txt`, `/openapi.yaml`. | Live `GET` probes (`CF-RAY: ...-NRT`, `2026-12-26T17:40–17:51Z`) |
| **Cloudflare challenge on `.json` API** | **None observed** across all tested `.json` endpoints (`/posts.json`, `/posts/<id>.json`, `/popular.json`, `/pools.json`, `/pools/<id>.json`, `/notes.json`, `/comments.json`, `/tags.json`, `/tags/autocomplete.json`, `/users.json`, `/users/<id>.json`, `/users/me.json`, `/wiki_pages.json`, `/help/*.json`, `/post_sets.json`, `/artists.json`, `/favorites.json`). | Live `GET` probes |
| **Empty `User-Agent` on `/posts.json`** | Returned `200 OK` in live testing, **contrary to `floof:api` policy** (*"A non-empty User-Agent header is required... DO NOT impersonate a browser user agent"*). Exyz should still send a descriptive non-browser `User-Agent`. | Live `GET /posts.json?limit=1` with `-A ""`; `floof:api` |
| **API `openapi.yaml` note** | `DRLaDRLa/floofgens/openapi/openapi.yaml` exists in the repo but still carries upstream e621 metadata (`title: e621`, `servers: e621.net, e926.net`). Do **not** treat its `servers:` block as Floofgens-specific. | [`openapi/openapi.yaml`](https://github.com/DRLaDRLa/floofgens/blob/master/openapi/openapi.yaml) |

---

## 2. Live Response & Schema Findings (v2 Default vs `?v1=true`)

### 2.1 Post Payload Formats (`JsonResponseHelper#pick_json_format`)

From [`app/controllers/concerns/json_response_helper.rb`](https://github.com/DRLaDRLa/floofgens/blob/master/app/controllers/concerns/json_response_helper.rb) and live probes:

| Query param | Top-level shape | `tags` field | Media fields | Blueprint / Status |
| --- | --- | --- | --- | --- |
| *(default, no param)* | `[Post, ...]` (list) or `Post` (detail / `?md5=`) | Flat `string[]` | `files.{meta, original, preview:{jpg,webp}, sample:{jpg,webp}, video?}` | `PostBlueprint` `:basic` (**recommended**) |
| `?mode=extended` | `[Post, ...]` or `Post` | Object keyed by all 9 categories (`general`, `artist`, `contributor`, `copyright`, `character`, `species`, `invalid`, `meta`, `lore`) | Same `files` object | `PostBlueprint` `:extended` (**needed for Exyz `tag_groups` & `artists`**) |
| `?mode=thumbnail` (or `thumbnails`) | `[PostThumbnail, ...]` | Space-separated `string` | Flat `preview_url`, `preview_webp`, `sample_url`, `file_url`, `preview_width`, `preview_height` | `PostThumbnailBlueprint` |
| `?v1=true` | `{"posts": [...]}` or `{"post": {...}}` | Categorized dict (9 categories) | `file`, `preview:{url,alt}`, `sample:{has,url,alt,alternates}` | `PostLegacyBlueprint` (*"opt-in via `?v1=true` until it is removed"*) |

### 2.2 Observed Live `PostBlueprint` (v2) Fields

Sampled from `GET /posts.json?limit=2`, `GET /posts.json?mode=extended&limit=2`, `GET /posts.json?tags=type:mp4&limit=1`, `GET /posts.json?tags=type:webm&limit=1`, and `GET /posts.json?tags=type:gif&limit=1`:

- Top-level keys (identical on list and `GET /posts/<id>.json`):
  `id`, `created_at`, `updated_at`, `change_seq`, `files`, `uploader_id`, `uploader_name`, `approver_id`, `stats`, `flags`, `has`, `relationships`, `pools`, `rating`, `locked_tags`, `sources`, `description`, `tags`
- `files`:
  - `meta`: `{ md5, ext, size, duration (float|null), has_sample (bool) }`
  - `original`: `{ width, height, url (string|null) }`
  - `preview`: `{ width, height, jpg (string|null), webp (string|null) }`
  - `sample`: `{ width, height, jpg (string|null), webp (string|null) }` *(falls back to original URL when `has_sample: false`)*
  - `video` *(only when `post.is_video?`, i.e., `mp4`/`webm`)*:
    - `has: true`
    - `original: { fps, codec, size, width, height, url }`
    - `variants`: object keyed by extension (e.g., `"mp4"` on a WebM post → `..._alt.mp4`, `avc1.4D401E`, `1964x1080`)
    - `samples`: object keyed by size (e.g., `"480p"`, `"720p"` on a WebM post → `..._480p.mp4`, `..._720p.mp4`)
    - Note: on the probed MP4 post (`id=201623`), `variants` and `samples` were both `{}`.
- `stats`: `{ score: { up, down, total }, fav_count, is_favorited, vote (-1|0|1), comment_count, hotness }`
- `flags`: `{ pending, flagged, note_locked, status_locked, rating_locked, deleted }`
- `has`: `{ parent, children, active_children, notes, sample }`
- `relationships`: `{ parent_id (int|null), children (int[]) }`
- `rating`: `"s"`, `"q"`, or `"e"` (all three returned unauthenticated)
- `sources`: `string[]` (split on `\n`)
- `pools`: `int[]`
- `deleted` posts: `GET /posts.json?tags=status:deleted&limit=1` returned `200 OK` (1 post, `flags.deleted: true`). Note `PostBlueprint` sets `files.*.url` to `null` when `!post.visible?`.

### 2.3 Other Live Endpoint Samples

- **`GET /popular.json`**:
  - `GET /explore/posts/popular.json` → `301 Moved Permanently` → `https://floofgens.net/popular.json` (preserving query string).
  - Supports `date=YYYY-MM-DD`, `scale=day|week|month`, `safe_mode=true`, `mode=extended`, `v1=true`.
  - **Live proof of `safe_mode`**:
    - `GET /popular.json?date=2026-12-25&scale=day&tags=rating:s` → `75` posts, ratings **`{'q', 'e', 's'}`** (`tags` param is **ignored**!).
    - `GET /popular.json?date=2026-12-25&scale=day&safe_mode=true` → `14` posts, ratings **`{'s'}`** (filtered server-side!).
    - Note: `PostSets::Popular#posts` (`app/logical/post_sets/popular.rb:23-30`) calls `paginate_posts(1)` (single page, up to 75 posts observed) and applies `q = q.where(rating: "s") if CurrentUser.safe_mode?`.
- **`GET /pools.json?limit=2` & `GET /pools/732.json`**: `200 OK`. Keys: `id`, `name`, `creator_id`, `description`, `is_active`, `post_ids`, `created_at`, `updated_at`, `category` (`"series"` | `"collection"`), `creator_name`, `post_count`. Supports `search[category]=series|collection`, `search[order]=name|created_at|updated_at|post_count`, `search[name_matches]`, `search[description_matches]`, `page`, `limit`.
- **`GET /notes.json?limit=2`**: `200 OK`. Keys: `id`, `creator_id`, `post_id`, `x`, `y`, `width`, `height` (integer pixels), `is_active`, `body`, `created_at`, `updated_at`, `version`, `creator_name`. Supports `search[post_id]`, `search[is_active]`, `limit`.
- **`GET /comments.json?group_by=comment&search[post_id]=201590&limit=2`**: `200 OK`. Keys: `id`, `created_at`, `updated_at`, `post_id`, `creator_id`, `body`, `score`, `updater_id`, `do_not_bump_post`, `is_hidden`, `is_sticky`, `warning_type`, `warning_user_id`, `creator_name`, `updater_name`, `vote`.
  - **Trap**: `GET /posts/201590/comments.json?limit=2` returns `200 OK` with **`{"html":"<article class=\"comment ...>"}`**, not a JSON array.
- **`GET /tags/autocomplete.json`**:
  - `search[name_matches]=can&expiry=7` → `200 OK`, `10` items: `{ id, name, post_count, category, antecedent_name }`.
  - `search[name_matches]=can&limit=20` → still **`10` items** (ignores `limit`).
  - `search[name_matches]=a` (1 char), `ca` (2 chars), or `k*&search[category]=1` → **`400 Bad Request`** `{"error":"bad request"}`.
  - Serves CORS `access-control-allow-origin: *`, `Cache-Control: private; max-age=0` (separate autocomplete handler; not present in `config/routes.rb`).
- **`GET /tags.json`**:
  - `search[name]=canine,anthro` → `200 OK`, returns exact matches with `id`, `name`, `post_count`, `category` (`0..8`), `related_tags`, `related_tags_updated_at`, `created_at`, `updated_at`, `is_locked`.
  - `search[name_matches]=k*&search[category]=1&search[order]=count&limit=5` → `200 OK`, `5` artist tags (works for `artist_suggestions`!).
- **`GET /users.json`, `/users/:id_or_name.json`, `/users/me.json`**:
  - `GET /users/63.json` and `GET /users/kbi.json` both return `200 OK` (`UserBlueprint` `:full` view; `favorite_count: null` when target has privacy mode enabled).
  - `GET /users/me.json` unauthenticated returns `200 OK` with `{"id":null,"name":"Anonymous","level":0,"level_string":"Anonymous",...}` (no `SELF` fields).
  - `GET /users/63.json` has `avatar_id: 195338, has_cropped_avatar: false`. `GET /posts/195338.json` returns `200 OK` with `preview.{jpg,webp}`. (Note: `/avatars/63.json` is not a route — not defined in `config/routes.rb`.)
- **`GET /favorites.json?limit=1`** (unauthenticated): `404 Not Found` (`{"success":false,"message":"Not found","code":null,"reason":"not found"}`), because `FavoritesController#index` calls `User.find(params[:user_id] || CurrentUser.user.id)` where `CurrentUser.user.id` is `nil`.
- **`GET /posts.json?tags=fav:kbi`** and **`GET /posts.json?tags=fav:!63`** (and `favoritedby:kbi` / `favoritedby:!63`): all returned `403 Forbidden`: `{"success":false,"message":"Access Denied: This user's favorites are hidden","code":null,"reason":"Access Denied: This user's favorites are hidden"}` (proving **both username and `!<id>` syntax are supported**). `fav:invalid` returned `200 OK []`.
- **`GET /post_sets.json?limit=2`** and **`GET /artists.json?limit=2`**: both `200 OK` (standard Glutamate schemas; not currently required by `SiteAdapter`).

---

## 3. `SiteAdapter` Parity Matrix

Compares every method in `android-bridge/src/adapter.rs` against **Floofgens live v2 (default)**, **`e621-api`**, and **`blep-api`**.

| `SiteAdapter` method | Floofgens Endpoint & Params | `e621-api` parity | `blep-api` parity | Verification & Notes |
| --- | --- | --- | --- | --- |
| `search(tags, page, limit, auth)` | `GET /posts.json?mode=extended&tags=...&page=...&limit=...` | Different default shape (v2 array + `files` + `stats` + `has`); legacy opt-in `?v1=true` | **Near-identical** (v2 `PostBlueprint` matches Blep's Glutamate lineage) | Live verified (`200 OK`). Max `limit=320`, max numbered `page=750`, max `tags=40`; supports `a<id>`/`b<id>` cursor pages & `safe_mode=true`. |
| `popular(scale, date, safe_only, auth)` | `GET /popular.json?date=...&scale=...&mode=extended[&safe_mode=true]` | Path differs (`/explore/posts/popular.json` → `301` `/popular.json`) + v2 shape | Same path `/popular.json` + v2 shape; **bonus**: `safe_mode=true` works server-side | Live verified (`200 OK`). Do **not** rely on `tags=rating:s` (ignored). |
| `account_avatar(safe_only, auth)` | `GET /users/me.json` → `avatar_id`, then `GET /posts.json?tags=id:<avatar_id>[+rating:s]` (or cropped avatar URL) | Partial (uncropped post preview works identically; cropped avatars use `sm.avatar_url` when `has_cropped_avatar == true`) | Blep sets `SUPPORTS_AVATARS = false` | **Partially verified**: uncropped `avatar_id` → post preview verified (`kbi` / post `195338`); **cropped avatar URL pattern & authed `/users/me.json` unverified without auth**. |
| `avatar_previews(ids, safe_only)` | Batch `GET /posts.json?tags=id:a,b,...[+rating:s]&mode=extended` | Same pattern as e621 (v2 `files.preview.{webp,jpg}`) | Unsupported in Blep | Verified for single ID (`id:195338`, `rating:s+id:195338`). |
| `tag_counts(tags)` | `GET /tags.json?search[name]=t1,t2,...` | Identical | Identical | Live verified (`200 OK`). |
| `post(id, auth)` | `GET /posts/<id>.json?mode=extended` | Different default shape (v2); `?v1=true` returns `{"post":...}` | Near-identical (v2 `PostBlueprint`) | Live verified (`200 OK`). Also `GET /posts.json?md5=<md5>` works. |
| `notes(post_id, auth)` | `GET /notes.json?search[post_id]=<id>&search[is_active]=true&limit=320` | Identical fields (`id,creator_id,post_id,x,y,width,height,is_active,body,created_at,updated_at,version,creator_name`) | Identical | Live verified (`200 OK`, sample `id=330`). |
| `pools(query, auth)` | `GET /pools.json?search[...]` | Identical fields & `category`/`order` enums | Identical | Live verified (`200 OK`, `series` and `collection`). |
| `pool(id, auth)` | `GET /pools/<id>.json` | Identical | Identical | Live verified (`200 OK`, `id=732`). |
| `comments(post_id, page, auth)` | `GET /comments.json?group_by=comment&search[post_id]=<id>&page=<p>&limit=10` | Identical fields (incl. `vote`, `warning_type`, `warning_user_id`, `creator_name`, `updater_name`) | Identical | Live verified (`200 OK`). **Avoid `/posts/<id>/comments.json`** (returns HTML in JSON). |
| `create_comment(post_id, body, auth)` | `POST /comments.json` (`comment[post_id]`, `comment[body]`, optional `comment[do_not_bump_post]`) | Same contract (`201 Created`, `CommentBlueprint`) per `CommentsController#respond_with_comment` | Same contract | **Unverified live (requires auth).** Source-verified in `app/controllers/comments_controller.rb`. |
| `suggestions(prefix)` | `GET /tags/autocomplete.json?search[name_matches]=<prefix>&expiry=7` | Differs: **min 3 chars** (`<3` → `400`), **max 10 items** (ignores `limit=20`), rejects `*` and `search[category]` | Likely identical trap if prefix < 3 or expects 20 | Live verified (`200 OK` for `can`, `400` for `a`/`ca`/`k*`). |
| `artist_suggestions(prefix, auth)` | `GET /tags.json?search[name_matches]=<prefix>*&search[category]=1&search[order]=count&search[hide_empty]=true&limit=20` | Identical | Identical | Live verified (`200 OK`, 5 artist tags for `k*`). |
| `settings(auth)` | `GET /users/me.json` (or `GET /users/<id>.json`) | Same `SELF` fields in `UserBlueprint` (`blacklisted_tags`, `blacklist_users`, `enable_safe_mode`, `comment_threshold`, `hide_comments`, `description_collapsed_initially`, `show_post_statistics`, `avatar_id`, `profile_about`, `profile_artinfo`) | Same (`UserBlueprint` `:full` view) | **Unverified live with auth.** Anonymous `GET /users/me.json` verified (`id: null`). Source-verified in `app/blueprints/user_blueprint.rb`. |
| `save_settings(id, changes, auth)` | `PATCH /users/<id>.json` (`user[...]`) | Same permitted params in `UsersController#user_params` | Same | **Unverified live (requires auth).** Source-verified in `app/controllers/users_controller.rb:262-278,355-375`. |
| `verify(auth)` | `GET /users/me.json` (reject `id == null \|\| id == 0 \|\| name == "Anonymous"`) | Works identically; **returns `200` Anonymous when unauth** (must check `id`/`name`, just like `E621Adapter::verify`!) | Matches `blep.rs` | Anonymous response verified live (`200 OK`); **authenticated response unverified live**. |
| `favorites(page, limit, safe_only, auth)` | `GET /favorites.json?page=<p>&limit=<l>&mode=extended` (or `GET /posts.json?tags=fav:!<id>[+rating:s]`) | `E621Adapter` searches `fav:<username> rating:s` | `BlepAdapter` calls `/favorites.json` and ignores `safe_only` | **Trap**: `PostSets::Favorites#posts` passes **`enable_safe_mode: false`**, so `/favorites.json` does **not** filter explicit posts even with `safe_mode=true`. Filter client-side or use `/posts.json?tags=fav:!<id>+rating:s` (unverified live with auth). |
| `set_favorite(id, enabled, auth)` | `POST /favorites.json` (`post_id=<id>`) / `DELETE /favorites/<id>.json` | Same paths; returns `{ post_id, favorite_count }` | Same contract | **Unverified live (requires auth).** Source-verified in `app/controllers/favorites_controller.rb:46-76` (60/min `429` cap). |

> **Adapter design takeaway**: Floofgens is architecturally a **Glutamate / `blep-api` v2** site (not legacy `e621-api` v1). Reusing or generalizing the `blep-api` client (with `safe_mode=true` support on `/popular.json`, 3-char minimum on autocomplete, `favorites` safe-mode handling, and optional `SUPPORTS_AVATARS`) avoids relying on deprecated `?v1=true`.

---

## 4. `SearchDialect` Comparison (`floof:cheatsheet`)

From `GET /wiki_pages/floof:cheatsheet.json` (`updated_at: 2026-11-12T22:15:23.861-05:00`) vs `app/src/main/java/net/exyz/app/model/SearchDialect.kt`:

- **`rating`**: `s` (`safe`), `q` (`questionable`), `e` (`explicit`).
- **`type`**: `jpg`, `png`, `gif`, `mp4`, `webm` *(live `GET /posts.json?tags=type:swf&limit=1` returned `[]`; `webp` is absent from `floof:cheatsheet` — verify before advertising)*.
- **`status`**: `active`, `pending`, `deleted`, `flagged`, `modqueue`, `any` *(no `all`, matches Blep)*.
- **`date`**: `today`, `yesterday`, `day`, `week`, `month`, `year`, `decade`, plus `yesterweek`, `yestermonth`, `yesteryear`, `*_days_ago`/`*_weeks_ago`/`*_months_ago`/`*_years_ago`, `*_yesteryears_ago`, and ranges (`date:year..month`).
- **`order`**: **121** documented tokens (includes `*_asc` / `*_desc` and shorthand aliases absent from both Exyz dialects):
  - `id`, `id_asc`, `id_desc`, `hot`, `random`, `landscape`, `portrait`
  - `score`, `favcount`, `duration`, `mpixels`, `filesize`/`size`, `ratio`/`aspect_ratio`, `tagcount`, `note`, `change`, `md5`
  - `created`/`created_at`, `updated`/`updated_at`
  - `comment`/`comm`, `comment_bumped`/`comm_bumped`, `comment_count`/`comm_count`
  - `general_tags`/`gentags`, `artist_tags`/`arttags`, `contributor_tags`, `copyright_tags`/`copytags`, `character_tags`/`chartags`, `species_tags`/`spectags`, `invalid_tags`/`invtags`, `meta_tags`/`metatags`, `lore_tags`/`lortags`
  - *(Note: `approved`, `deleted`, `flagged`, `pending` orders from `BLEP_SEARCH_DIALECT` are not listed in `floof:cheatsheet`.)*
- **Booleans & relationships**: `hasdescription:`, `hassource:`, `inpool:`, `ratinglocked:`, `notelocked:`, `ischild:`, `isparent:`, `parent:` (`none` or ID), `source:` (`none` or wildcard), `pending_replacements:`.
- **Owner / vote prefixes**: `user:`, `user_id:`, `approver:`, `commenter:`, `noter:`, `noteupdater:`, `deletedby:`, `delreason:`, `fav:`, `favoritedby:`, `voted:`, `votedup:`, `upvote:`, `voteddown:`, `downvote:`. Both username and `!<id>` syntax work (`fav:kbi` and `fav:!63` both returned the same `403` hidden-favorites error).
- **Recommended `IdentityPolicy`**: `IdentityMode.SERVER_CANONICAL_WITH_ID` with `FavoriteOwnerSyntax.BANG_ACCOUNT_ID_OR_USERNAME` (matches Blep and resolves via `GET /users/me.json`).

---

## 5. Authentication, Rate Limits & Error Codes

### 5.1 Authentication ([`app/logical/session_loader.rb`](https://github.com/DRLaDRLa/floofgens/blob/master/app/logical/session_loader.rb))

- **Accepted schemes** (on `.json`, `.xml`, `.atom` requests from API clients/fetch — browser navigations are rejected):
  1. **HTTP Basic Auth** (`Authorization: Basic base64(login:api_key)`) — **recommended** by `floof:api`.
  2. Query params `login` + `api_key`.
  3. OAuth2 Bearer token (`WWW-Authenticate: Bearer error="insufficient_scope"` / `invalid_token` on scope/level failures).
- **Bad credentials behavior (live verified)**: `GET /favorites.json?limit=1` with `-u invalid:invalid` returned `401 Unauthorized` with `{"success":false,"message":"SessionLoader::AuthenticationFailure",...}`.
- **API key creation**: requires an account + generated API key (`floof:api` notes login fails without a generated key; route `/users/:id/api_key` redirects to `/api_keys`).

### 5.2 Rate Limits & Hard Query Caps

| Limit | Value | HTTP Status & Header | Source |
| --- | --- | --- | --- |
| Documented API request rate | Hard limit **2 req/s**; recommended **≤1 req/s** sustained | `503 Service Unavailable` | `floof:api` wiki |
| Authenticated write token bucket (`api_check`) | Member burst **60**, Privileged **90**, Former staff **120** (`api_regen_multiplier: 1`); **non-GET/non-HEAD only** | `429 Too Many Requests` (`"Throttled: Too many requests"`), `X-Api-Limit` header | `app/controllers/application_controller.rb:126-147`; `app/models/user.rb:679-681,917-935` |
| Favorites write cap (`throttle_favorites`) | **60 / minute** per user (`create` + `destroy`) | `429 Too Many Requests` | `app/controllers/favorites_controller.rb:9,78-80` |
| Posts `limit` cap | **0–320** | `410 Gone` (`"Limit must be between 0 and 320."`) | Live verified + `Danbooru::Paginator` (`max_per_page = 320`) |
| Numbered `page` cap | **750** | `410 Gone` (`"You cannot go beyond page 750. Please narrow your search terms."`) | Live verified + `max_numbered_pages = 750` |
| Tag query cap | **40** tags (even anonymous!) | `422 Unprocessable Entity` (`"You cannot search for more than 40 tags at a time"`) | Live verified (`40` → `200`, `41` → `422`) + `tag_query_limit = 40` |
| Autocomplete min length / cap | Min **3 chars**, max **10 items**, no `*`/`category` | `400 Bad Request` (`{"error":"bad request"}`) | Live verified |
| Default favorite limit | **100,000** (200,000 if `raised_favorite_limit`) | — | `config/danbooru_default_config.rb:137-139`; `app/models/user.rb:912-915` |

> **Error-code note**: `ErrorCode` in `android-bridge/src/wire.rs` maps `401→Auth`, `403→Denied`, `404→NotFound`, `410→PageLimit`, `400|412|422→BadRequest`, `429|503→Limited`. All observed Floofgens statuses match Exyz's existing mapping cleanly (`floof:api` also lists custom `420`, `421`, `423`, `424`, `520`, `522`, `524` which fall through to `Network` unless specialized). No `X-RateLimit-*` or `Retry-After` headers were observed on normal `200 OK` responses; `429`/`503` throttling was intentionally not triggered.

---

## 6. Legal, Consent, Help Routes & Official Theme Colors

### 6.1 Legal & Help Routes (`config/routes.rb` + wiki JSON)

| Purpose | Path | Backing Wiki Page | Revision / `updated_at` | Key Facts |
| --- | --- | --- | --- | --- |
| **Terms of Use** | `/terms_of_use` (`/static/terms_of_service` redirects here) | `floof:terms_of_service` | **2026-11-16** (`2026-11-16T04:48:25.800-05:00`) | Operator: **Bordssalt**, Swedish non-profit association (*ideell förening*), Gothenburg, Sweden. **18+ only**. AI-generated art imageboard. |
| **Privacy Policy** | `/static/privacy` | `floof:privacy_policy` | **2026-11-20** (`2026-11-20T13:44:48.529-05:00`) | GDPR data controller: Bordssalt. Stores username, email, hashed password, settings, IP addresses on contributions/account. |
| **Takedown Policy** | `/static/takedown` | `floof:takedown_new` | `2026-11-13` | Linked from Terms section 3. |
| **Code of Conduct** | `/static/code_of_conduct` | *(referenced by Terms)* | — | Applies with Terms and Privacy Policy. |
| **API Key Help** | `/help/api#basics` | `floof:api` | `2026-11-12` (help record) | Matches `SiteRoutes` default `/help/api#basics` (`[#Basics]` anchor exists in wiki BBCode). **Outdated on v2 schema** (section 2). |
| **Theme settings** | `/static/theme` → `301` `/users/settings?tab=appearance` | — | — | Not a standalone theme page. |

> **Client implication**: All HTML legal/help URLs above are behind Cloudflare's managed challenge. Open them in the user's browser / Custom Tab via `SiteRoutes` — never fetch them through `android-bridge`.

### 6.2 Official Theme Color Roles (`DRLaDRLa/floofgens`)

Per [`app/javascript/src/js/utility/storage/early_settings.json`](https://github.com/DRLaDRLa/floofgens/blob/master/app/javascript/src/js/utility/storage/early_settings.json):
- **Default `Theme.Main`**: **`"bloodlust"`**
- Default `Theme.Extra`: `"space"`
- Default `Theme.Logo`: `"pride"` (options: `default`, `default-no-text`, `pride`, `pride-no-text`)
- Available themes: `hexagon`, `bloodlust`, `pony`, `forest`, `minty`, `serpent`, `hotdog`.

Exact CSS variables of default **`bloodlust`** ([`_theme_bloodlust.scss`](https://github.com/DRLaDRLa/floofgens/blob/master/app/javascript/src/styles/themes/_theme_bloodlust.scss)):

| CSS Variable | Hex Value | Material 3 / `generate-site-palettes.mjs` Role |
| --- | --- | --- |
| `--color-background` | `#000000` | `surface` / `surfaceContainerLowest` |
| `--color-foreground` | `#222222` | `surfaceContainer` |
| `--color-section` | `#333333` | `section` / `surfaceContainerHighest` |
| `--color-text` | `#ffffff` | `onSurface` |
| `--color-text-muted` | `#cbb295` | `muted` / `onSurfaceVariant` |
| `--color-link` | `#ffee95` | `onPrimaryContainer` |
| `--color-link-hover` | `#f68b00` | `secondary` |
| `--color-button-active` | `#e8c446` | `primary` |
| `--color-dtext-section` | `#427982` | `tertiary` |
| `--color-rating-explicit` / `--color-score-negative` | `#e45f5f` | `error` |
| `--color-rating-safe` / `--color-score-positive` | `#3e9e49` | *(safe/positive accent)* |

> **Branding collision**: Every single seed color of Floofgens's default `bloodlust` theme (`#e8c446`, `#f68b00`, `#427982`, `#cbb295`, `#333333`, `#000000`, `#ffee95`) is **byte-for-byte identical** to Exyz's existing `Blep` entry in `tools/generate-site-palettes.mjs`. To keep sites visually distinct in Exyz's switcher, consider picking one of Floofgens's alternate bundled dark themes as inspiration (e.g., `minty`: bg `#0b1914`, fg `#12251e`, section `#1b382d`, link `#98d8bd`, button-active `#ebd06b`; or `pony`: bg `#250D51`, fg `#2f175c`, section `#453269`), or differentiating via icon/accent/surface while respecting `bloodlust`.

---

## 7. Open Gaps & Auth-Gated / Unverified Items

Cannot be verified without a registered Floofgens account (18+ Terms acceptance required) or without triggering rate-limit/WAF rules:

1. **Authenticated `GET /users/me.json` & `GET /users/<id>.json` responses** (confirm exact `SELF` field values, `api_burst_limit`, `tag_query_limit` runtime override if any on production).
2. **Write endpoints live behavior**: `POST /comments.json`, `POST /favorites.json`, `DELETE /favorites/<id>.json`, `PATCH /users/<id>.json` (`save_settings`). Confirm whether Cloudflare applies extra challenges to `POST`/`PATCH`/`DELETE` `.json` requests.
3. **Authenticated `GET /favorites.json` and `GET /posts.json?tags=fav:!<id>+rating:s`** (including verifying whether `favorites.json` returns explicit posts when `safe_mode=true` is passed, as source code indicates).
4. **Cropped avatar URL format** (`has_cropped_avatar: true`): `UserAvatarUrlCache` calls `storage_manager.avatar_url(user.id, "webp"|"jpg", timestamp: user.updated_at.to_i)`, whose concrete live URL prefix on `static1.floofgens.net` was not observed.
5. **Production `Retry-After` / `429` / `503` header format** under real rate limiting (not triggered intentionally).
6. **Non-`NRT` regional behavior**: whether the Free Speech Coalition age-verification integration (`assets.freespeechcoalition.com` / `api.freespeechcoalition.com`) blocks or gates `.json` API requests from regulated jurisdictions.
7. **Live `type:webp` search support**: present in `E621_SEARCH_DIALECT` / `BLEP_SEARCH_DIALECT`, absent from `floof:cheatsheet`.

---

## 8. Primary Sources

- Live API probes (2026-12-26 UTC, `User-Agent: Exyz/0.14.0 (API research)`):
  - `https://floofgens.net/posts.json?limit=2`, `?mode=extended&limit=2`, `?mode=thumbnail&limit=1`, `?v1=true&limit=1`, `?md5=bc64c9d7d8619762cebc086f1e87eea9`, `?tags=type:mp4|webm|gif|swf&limit=1`, `?tags=status:deleted&limit=1`, `?safe_mode=true&tags=rating:e&limit=1`, `?limit=500`, `?limit=321`, `?page=1000&limit=1`, `?tags=a1+...+a41`
  - `https://floofgens.net/posts/201625.json`, `https://floofgens.net/posts/195338.json`, `https://floofgens.net/posts/201590/comments.json?limit=2`
  - `https://floofgens.net/popular.json`, `https://floofgens.net/explore/posts/popular.json`, `https://floofgens.net/popular.json?date=2026-12-25&scale=day&tags=rating:s`, `https://floofgens.net/popular.json?date=2026-12-25&scale=day&safe_mode=true`
  - `https://floofgens.net/pools.json?limit=2`, `https://floofgens.net/pools/732.json`
  - `https://floofgens.net/notes.json?limit=2`
  - `https://floofgens.net/comments.json?group_by=comment&limit=2`, `https://floofgens.net/comments.json?group_by=comment&search[post_id]=201590&limit=2`
  - `https://floofgens.net/tags/autocomplete.json?search[name_matches]=can&expiry=7`, `?search[name_matches]=can&limit=20`, `?search[name_matches]=a`, `?search[name_matches]=ca`, `?search[name_matches]=k*&search[category]=1&limit=5`
  - `https://floofgens.net/tags.json?search[name]=canine,anthro`, `?search[name_matches]=k*&search[category]=1&search[order]=count&limit=5`
  - `https://floofgens.net/users.json?limit=2`, `https://floofgens.net/users/63.json`, `https://floofgens.net/users/kbi.json`, `https://floofgens.net/users/me.json`
  - `https://floofgens.net/favorites.json?limit=1` (unauth and invalid Basic Auth)
  - `https://floofgens.net/help/api.json`, `https://floofgens.net/help/cheatsheet.json`
  - `https://floofgens.net/wiki_pages/floof:api.json`, `floof:cheatsheet.json`, `floof:source_code.json`, `floof:about.json`, `floof:terms_of_service.json`, `floof:privacy_policy.json`
  - `HEAD https://static1.floofgens.net/data/preview/39/a3/39a3c4daba042421358aa5e7b6c94b4b.webp`, `.../sample/aa/78/aa78ffd9001f21ee498ed950c344ab2e_720p.mp4`, `.../39/a3/39a3c4daba042421358aa5e7b6c94b4b.png`
  - `HEAD https://static1.yepurd.com/`
- Official source repository [`DRLaDRLa/floofgens`](https://github.com/DRLaDRLa/floofgens) (`master` @ `2ce7ad3e052b`):
  - `config/routes.rb`, `config/danbooru_default_config.rb`, `openapi/openapi.yaml`
  - `app/controllers/application_controller.rb`, `posts_controller.rb`, `popular_controller.rb`, `favorites_controller.rb`, `comments_controller.rb`, `notes_controller.rb`, `pools_controller.rb`, `tags_controller.rb`, `users_controller.rb`, `static_controller.rb`, `concerns/json_response_helper.rb`
  - `app/blueprints/post_blueprint.rb`, `post_legacy_blueprint.rb`, `post_thumbnail_blueprint.rb`, `user_blueprint.rb`, `comment_blueprint.rb`, `note_blueprint.rb`, `pool_blueprint.rb`, `tag_blueprint.rb`
  - `app/logical/session_loader.rb`, `rate_limiter.rb`, `user_avatar_url_cache.rb`, `post_sets/popular.rb`, `post_sets/favorites.rb`
  - `app/models/user.rb`
  - `app/javascript/src/js/utility/storage/early_settings.json`
  - `app/javascript/src/styles/themes/_theme_bloodlust.scss`, `_theme_hexagon.scss`, `_theme_pony.scss`, `_theme_forest.scss`, `_theme_minty.scss`, `_theme_serpent.scss`, `_theme_hotdog.scss`
