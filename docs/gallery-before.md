# GalleryApp before the #153 changes

## Evidence boundary

For the integrated source map, comparison of observations and replay commands see [GalleryApp after #153](gallery-after.md). The historical scope descriptions below refer to acquisition at the inspected revision. The Search-only and Post-only experiments measure alternative keys in a small NavDisplay host. The production baseline uses the real GalleryApp and a controlled Site.

This is a source map at `9bf15449df0484dedf67b328fa9477224d9a315c` for #189. Both the integration checkout and the isolated ticket checkout had clean status at inspection. `git merge-base --is-ancestor c5bb353 HEAD` succeeded, so #139 shared Pool selections are present. #89 and #95 established a single typed Navigation 3 stack, entry decorators, predictive Back and lightweight routes. #96 (`aeffbcd`, `bdae670`) and #97 (`08bde97`) split session and destination logic. Acquisition sites below establish actual scopes. `f943444` added covered Search tracking, `9645d3d` guarded automatic redisplay, `d6860d9` changed refresh and filtering, and `d1c8e44` reconciled Backup changes. Earlier issue descriptions can predate these changes.

Keep ADRs 0001–0007 in [docs/adr](adr) and the #153 decisions for 0008–0009. The latter are in the issue at this revision. The storage, Room Notes, JNI, transfer, Backup and update boundaries remain intact. Use #149 for Pool order, access and settlements, #150 for identity, policy and activation, #151 for guarded Backup reconciliation and #152 for installer handoff. A confirmed cached Post filter can permit reading while full account and comment preferences are unavailable.

## Dependencies at the inspected revision

Arrows show calls, supplied dependencies or observations. Paths below are relative to `app/src/main/java/net/exyz/app`.

```mermaid
flowchart TD
    M[MainActivity] --> C[AppContainer]
    M --> A[BackupRestoreViewModel and AppUpdateViewModel]
    M --> H[SiteSessionHost]
    C --> R[SettingsRepository, Room and DownloadCoordinator]
    C --> L[SiteLibraryRepositories per Site]
    H --> O[Site ViewModelStoreOwner]
    H --> S[SiteSessionContainer]
    S --> L
    S --> P[SiteSession, policy, votes, caches and Pool coordinator]
    P --> G[Gateways and NativeClient]
    M --> X[GalleryApp]
    X --> A
    X --> R
    X --> S
    X --> N[AppNavigator and NavDisplay]
    N --> O
    N --> E[Saveable and ViewModel entry decorators]
    E --> F[Search feed, profile, Post and Pool detail owners]
    X --> V[Root feed, Popular, Favorites, Subscriptions, Library and Pools]
    O --> V
    F --> P
    V --> P
    V --> L
    X --> B[Shell, visibility, grids, overlays and adaptive chrome]
    B --> V
    B --> F
    B --> R
    B --> N
    F --> N
```

`GalleryApp` changes for independent reasons. It registers routes, chooses transitions and chrome, constructs owners, combines policy and presentation, selects list sources, reacts to identity, issues navigation and library commands, and coordinates global notices. `shell(target, section, settingsPage, entrySearchVm)` closes over the root collectors, grids and navigation functions. Its short signature hides these inputs. `SearchScreen` reads the Site through its model and gets both the model and collected state. The shell passes display, inheritance and setters, pane and drawer signals, snackbar, menu, results slot and submission callbacks through to it. Grid actions depend on the selected target even when the cards are identical.

Detail receives the selected Post, policy, previous and next, account and vote state, downloads, playback options, settings writers, Notes, comments, tags, subscription and Pool actions. The host also supplies `LocalMediaCacheScope`, `LocalImmersiveUiState`, the ambient store owner, window size and resource strings. Account generation and credentials are read directly in addition to observed state. The profile lookup map and the History order are extra sources of traversal context outside the route. `sourceFor(Search)` returns an empty list even though the Search results slot gets the entry feed.

## Owners and release points

| Fact | Creator and writer | Sharing, restoration and invalidation |
| --- | --- | --- |
| Site choice, consent, theme and display | `MainActivity` and SettingsRepository, `SiteTransition` animates the displayed Site | Stored preferences survive relaunch. Pending selection is saveable. Switching clears the old host and creates a new Site owner. |
| Session host, Backup and updates | Activity ViewModels, installer attached on resume and detached on pause | Retained over Activity recreation, cleared with Activity store. Backup and update durable recovery use their own stores. |
| Credentials, epoch, account generation, readiness, overrides, votes and caches | `SiteSessionHost` creates a `SiteSessionContainer` and store per active Site. `SiteSession` and preferences own mutations | Shared across entries. Session and account changes invalidate different work. Network recovery targets the active session. Releasing cancels work and clears the Site store. Caches are volatile. |
| Stack and Back | `GalleryApp` saves `NavBackStack<AppRoute>` by Site through `AppRouteBackStackSaver`. `AppNavigator` mutates it | Encoded routes recreate entries. Navigation pops or replaces entries, main navigation clears to Browse plus target. Decorators retain entry state while covered and release on removal. Route equality and entry identity differ for Search. |
| Browse, Popular, Favorites and Pools | Root `FeedViewModel`, `PopularViewModel`, `FavoritesViewModel`, `PoolsViewModel` | Site store, even when their pages are absent. Browse sort and period, Popular board period, Favorites filter and Pools query live in controllers. Load state and results are volatile. Active flags gate refresh. |
| Subscriptions | Root `SubscriptionsViewModel` and feed own selection, observed Posts, session seen IDs and suggestions. Repository writes membership and last-seen IDs | Site store retains the feed. Root projects unread badges through current policy. Observed rows can outlive one presentation. Durable artist records survive restart. Management sheet flag is saveable by Site and username. |
| Local library | Root `LibraryViewModel`, Site library repositories, Room and recording settings | Bookmarks, folders, History, Pool bookmarks and progress survive recreation. Root remembers folder state by Site, picker Post by Site and History order by Site and username. These are volatile. Pool tab is saveable. Folder dialogs live in content. |
| Search submission and draft | Entry `FeedViewModel` and `GalleryFeed` plus mirrored route query and filters. `SearchScreen` owns saveable text, editing and advanced sheet. VM also keeps a draft for suggestions | `entryId` keys content. Entry VM survives cover, not process death. New VM submits nonempty route criteria. Page, results, sort and period are absent from the route. Saved and recent queries use Site and account settings. Suggestions and quick settings are transient. |
| Scroll, panes and drawers | Root creates a group of grid states per destination, one group for all Searches. Root saveable `searchSidePaneVisible`, start drawer, end-drawer signal, bottom bar and snackbar. Search owns its saveable end drawer | Host survives page changes. Entry disposal clears end-drawer signal. Grid savers cannot identify which Search supplied a shared position. Width and layout mode select the visible surface. |
| Profile and Post | Profile entry owns profile, two grids and uploads/favorites VMs plus saveable tab. Post entry VM hydrates by ID and owns votes attachment, comments and Notes | Profile map keyed by entry and tab is rebuilt in the host. Detail route carries source and optional profile context. Entry removal releases the VM. Policy, account generation and revocations revalidate hydration. Entry `entered` is saveable, `opening` is volatile. |
| Pool detail, reader and transfers | Entry `PoolDetailViewModel`, reader composition cache and pager, Site coordinator, durable library progress. App download coordinator, root filter and quick-read state | Detail falls back to local pages for failed unknown order. Reader cache uses route and epoch. Page settlement writes progress independently of history. Download filter is saveable by username. Quick read resets on identity or navigation. Transfer records outlive the view. |

## Reactive effects and event crossings

Numbers refer to `ui/GalleryApp.kt` at the revision above. A launched effect also starts on composition entry and cancels on disposal or key change. A collector scoped to an entry VM can keep running when that composition is gone. Risks in the last column are hypotheses unless a source action is explicitly described.

| Trigger and scope | Meaning and writer | Invalidation and repeat risk |
| --- | --- | --- |
| 372 `SideEffect`, 234 `ActiveSearch.track` | Root publishes the reading Search ID after composition. Each entry VM collects it to set active and refresh dirty work | Reading overlays keep the underlying Search active. StateFlow conflates equal IDs. Entry clear cancels tracking. Overlap with policy refresh can issue redundant work. |
| 439–515 lifecycle collectors | Updates, settings, feeds, library, subscriptions, suggestions, account, downloads, policy, revoked and denied IDs feed root projections of display, History favorites, unread counts and Pool access | Lifecycle stops collection. Dependencies invalidate projections even when covered. These reads alone do not persist records. |
| 553 downloads, 559 Site and username | Root initializes downloads on IO and sets readiness. Clears artist suggestions | Re-entry can initialize again. Same username can hide an identity change. |
| 578 stack snapshot and profile map, 1502 profile entry and tab VMs | Prune removed profiles and register both tab sources | Account generation recreates the root map. Registration and removal can overlap during transitions. Memory only. |
| 583 reading destination | Root activates Browse, Popular, Favorites and Subscriptions | Overlay rules distinguish reading from navigation. Repeated activation interacts with dirty work. |
| 591 active destination | Previous destination comparison invokes subscription leave or ensures load | Previous value is host memory. A covering tag Search can look like a departure. Leave can persist read coverage. |
| 602 board period, 712 Browse loading/page, 718 Favorites loading/page, 724 artist/loading | Root resets or scrolls the corresponding grid on load or page presentation | Re-entry or refresh can move the viewport. No library write. |
| 606 session and epoch | Compare last epoch and generation, clear quick read and management on switch and invoke navigator account change | Equality skips initial event. Changed identity can prune covered details and collapse the stack to the latest Search. |
| 672 quick-read request, enabled and policy in `PoolQuickReadEffect` | Resolve bookmark target through local or online order, navigate and finish the matching request | Cancellation runs completion. A stale resolution could reopen a reader. Resolution alone is not a page settlement. |
| 694 update notice and About, 704 account error and route visibility | Update owner dismisses redundant notice. Root shows a snackbar then clears account error | Cancellation before clearing can repeat a notice. Neither action should replay an install or favorite. |
| 750 grid and layout `snapshotFlow`, 764 route, layout, header and bookmark tab | Compare position to hide bottom bar, reset visibility on context change | One host flag receives both events. Re-entry can change chrome without user scrolling. |
| 1199 Search loading, query, filters, page | Shell resets shared grid during loading and animates paginated results to top | Entry recomposition after cover can reset an existing anchor. No durable write. |
| 1205 `DisposableEffect(entrySearchVm)` | Dismiss suggestions on leaving composition | A covered VM can lose suggestions before entry removal. Does not itself submit. |
| 1419 entry creation, 1436 VM and navigator | Factory submits restored terms and filters. State collection mirrors changes into the matching route | Mirror compares criteria and uses entry ID. Factory submission can reorder or rewrite recent searches during cold restoration. |
| 1556 profile origin, Post and error | Detail supplies confirmed Post or denial to originating profile | Can repeat after re-entry. Must remain limited to the originating tab. |
| 1574–1585 route, target Site/ID and current route | Save entered flag. Volatile opening gate records permitted visible ID through `LibraryViewModel` | Cover, readiness or filter changes recreate the gate. Same-ID entries, delayed completion and restoration can lose or duplicate a deliberate visit. |
| 1724 local Posts, Site and detail, 1729 detail, safety, rules, waiting and local mode | Reopen current local detail after resolution. Refresh known online order in Pool bookmarks without replacing cover | Local records and policy restart IO. Re-entry can repeat bookmark metadata writes. |
| 1780–1836 reader entry, epoch and page | Restore verified visit cache and feed policy to reader. Settlement callback calls `recordPoolReadingProgress` | Reader verifies active page and access. Check timestamps across automatic redisplay and explicit page changes. |

`ui/search/SearchScreen.kt` synchronizes text on query, loading, page or error changes. Its text `snapshotFlow` sets editing and invokes `onQueryChange` for changed input. Pending policy makes that path call `feed.setQuery(draft)`, which can reach the route mirror. Drawer openness changes focus and informs chrome. `DisposableEffect(Unit)` clears that signal. `SideEffect` reports two-pane layout. Re-entry can overwrite text or emit a stale drawer closure. `FeedViewModel` observes saved-search epoch, query policy, favorite overrides, page size and pagination. Session change reuses its draft, invalidates suggestions and reloads scoped settings. A submit adds normalized nonblank terms to recents and refreshes when ready. Overlapping scoped loads and writes can change recent order.

| User action | Cross-screen path and writer | Repeat or scope risk |
| --- | --- | --- |
| Search submit, filters, saved or recent chip, tag, main destination | Search callbacks choose same-entry submit or `openSearch`. Normal changes forward filters. Detail tag calls `submitSearch`. Main route calls `openDestination` and closes transient UI | A blank Search route gets a new UUID on construction. Reselection can discard a draft. Same-entry edits should have a single Back step. |
| Browse, Popular, Favorites, Search or subscription list | Shell chooses raw and eligible rows, errors, empty and filtered states, refresh and paging callbacks. Post tap caches then opens detail | History uses captured order. Bookmarks recompute membership from the current effective filter. Profile uses tab map. Downloads use standalone local detail. Missing origins can narrow or widen traversal incorrectly. |
| Previous, next, related, profile, Pool | Host computes adjacent Posts, replaces top for neighbors and delegates related chain handling to navigator. Profile links push. Pool bookmarks and detail seed cache, then open detail or reader | Original sequence may change as live rows change. Settlements and visits have separate writers. |
| Local bookmark, History removal, remote favorite, vote, Notes or download | Library VM changes local records, Site or Favorites VM handles remote mutation or routes to Login, detail VM handles votes, download coordinator refreshes offline Notes and enqueues selections | Revalidate identity and eligibility at completion. Re-entry after Login must not replay mutations. |
| Subscription tap, neighbor, artist switch, leave and Mark all | Host marks tap and subscription neighbor before visible detail. `SubscriptionsViewModel` updates seen IDs and repository watermarks. Loaded pages seed baselines. Artist switch and leave require loaded and idle. Mark all uses observed rows | Related opens lack the same explicit call. Refresh-time leave can skip rows. A high watermark can conceal gaps. Repeated departure can write again. |
| Settings, Backup, sign-in, About and notices | Shell routes settings and account actions, forwards display updates to settings, Backup slot to Activity owner and update callbacks to update owner | Reconciliation can invalidate searches, policy and media. Permission return and retry stay with the update owner. |

## Reproduction and approved corrections

Use `-Android SearchJourneyTest` with the [isolated device procedure](verification.md). The production GalleryApp and NavDisplay run with `PoolGalleryFixture`, in-memory Room, guest policy, a local PNG and synthetic Site responses. The Activity provides the test store. This does not exercise launch consent or switching production Site stores. Capture `adb -s $serial logcat -d -s SearchJourney:I` for the run. The two logical windows are 390 × 800 and 1080 × 720 dp. Density and constraints change in the composition. Physical rotation and OS edge gestures require separate device evidence.

The test checks outgoing page and exact safe tags, and identifies actual results by visible Post ID. `fox` with minimum score 10 starts at 101, page two at 141, score 20 at 201, score alone at 301, `bear` at 401 and unfiltered `fox` at 501. The tag journey opens 153, follows `bear`, opens 409 and follows `fox`. On wide screens the first draft is edited beside results. On phones editing replaces results with suggestions. Both edit the last draft, close the saved drawer with Back, resize, cancel a predictive Back dispatch and return through both details. Compare logged visible anchors, panes, drafts, recent chips and blank reselection. Earlier logs selected composed nodes without checking viewport clipping, so their anchors cannot establish visible scroll positions. An observation of reset scroll, lost drafts or missing recent terms is not an expected defect assertion.

### Search observations before extraction

On `864cb58`, the isolated Android run `20261230-123248-3466286-29092-Android` passed three cases and stopped both tag journeys at the first committed Back. `summary.json`, `instrumentation.txt` and `search-observations.json` distinguish the following observations from the remaining #195 work.

| Action | Observed Site request and visible result |
| --- | --- |
| Submit padded `fox` and score 10, change score to 20, resubmit padded `fox`, then Back | `fox score:>=10 rating:s` → 101, `fox score:>=20 rating:s` → 201 twice, then Browse `rating:s` → 901. One Back covered both same-term submissions. |
| Submit only score 10, add `fox`, then Back | `score:>=10 rating:s` → 301, `fox score:>=10 rating:s` → 101. Back displayed 301 and one advanced filter. |
| Submit with guest policy pending | No result or request before release. First permitted request `fox score:>=10 rating:s` displayed 101. |
| Follow tags from page two on both layouts | First `fox` showed 101 then 141. Opening 153 and following `bear` showed 401. Opening 409 and following `fox` showed 501, then 201 after score 20. Both layouts retained `last draft` across drawer Back, resize and cancellation. |

Before leaving, the test positively displayed and opened 153 on page two and 409 on `bear`. The old trace reported 153 and 409 as composed anchors, but did not check viewport clipping. Wide displayed `first draft` beside results and phone displayed `fox`. The `bear` pane was closed on wide. After cancellation, the old trace reported 205 on wide and no composed Post on phone, where editing displays suggestions instead of a grid. These observations do not establish restored anchors. The half-progress title check did not see `#409`. The immediate title assertion after Back also failed. Neither check identified the destination reached, so these failures alone cannot establish a lost entry.

On `cbbc01f` the native baseline again timed out on both layouts at the first committed Back. A diagnostic run captured the Compose semantics before and after that Back in `v53/189f/20261230-131728-4731870-30280-Android/instrumentation.txt`: the Search field and Open saved searches remained visible, the field was not focused, and Close navigation menu was present before Back and absent afterward. The navigation drawer consumed Back; this was not evidence of a missing or unhydrated detail. The trace below also shows the drawer was already open before predictive Back was started, so cancellation did not establish why it opened. The test now dismisses the drawer if present and then continues the real journey, identifying details by their artwork and Searches by page and result range.

The targeted run `v53/189f/20261230-132037-1237874-6996-Android` passed all five cases, including phone and wide, with no skips. Its instrumentation transcript records these synthetic-data observations:

| Step | Wide | Phone |
| --- | --- | --- |
| First `fox` before detail | Page 2 anchor 153; draft `first draft`; pane open | Page 2 anchor 153; draft `fox` |
| `bear` before detail | Anchor 409; pane closed | Anchor 409; draft `bear` |
| Before and after canceled predictive Back | Last draft retained; navigation drawer already open; anchor 205 | Last draft retained; navigation drawer already open; editing hides grid |
| Drawer Back, then return | Drawer closed; Post 409, `bear`, Post 153 and first `fox` reached in order | Same |
| Returned `bear` | Page 1 anchor 401; pane open, draft `bear` | Page 1 anchor 401; draft `bear` |
| Returned first `fox` | Page 2 anchor 141; pane open, draft `first draft` | Page 2 anchor 141; draft `fox` |
| Blank Search reselection | `blank draft` replaced by an empty draft | Same |

The returned anchors differ from the previously visible 409 and 153, the wide `bear` pane changes from closed to open, and blank reselection loses its draft. These are observations of the current build, not preservation requirements; the approved target belongs to #195. The test asserts the user can retrace the full journey without pinning these differences. The logical window changes do not establish physical rotation or OS edge-gesture behavior.

### Additional baseline observations

The combined `baselineF` run at `be106403feb1ddd2c3b7768473281fe92e98ac41` passed 41 cases with zero skips. Its `instrumentation.txt` records the original outcomes for the [twelve groups](gallery-after.md#reader-journeys). Both Search paging modes lacked neighbors. History still exposed both neighbors on 12 after visiting 11 then 12. The folder detail lost its neighbors when 11 moved out, then gained Next again when the folder was deleted. The duplicate-11 trace ended with one detail after unwinding, and 13 remained the newest History entry. A separate 11 → 12 → Back trace retained the timestamps, while explicit unwind to 11 left 12 newest. These observations establish ordering and visible controls. The duplicate route printout alone cannot establish owner sharing.

The selected alpha list showed 39 new Posts and beta showed two. Opening shared 103 left both baselines at 50. Login coverage advanced alpha to 107, and the subsequent tag Search and detail re-entry left that value in place. Returning showed only beta unread. Leaving during a held refresh in a separate trace left alpha at 50 even after 901 arrived. These are two distinct departure errors. The late e621 response following a Site switch did leave Blep at Browse, and a new opening of 103 used Blep History.

The successful `191` run at `aa4204db1` recorded ten retained-task scenarios. Task 200 changed PID 8208 → 8369 and returned Search to 103 after showing 106 before the kill. Task 201 retained `fixturedraft` and requested `fixture`. Task 203 changed PID 9133 → 9345 and still offered Next after folder deletion. Completed 103 retained its timestamp through automatic redisplay and pending 999 left History empty. Each comparison uses the run's `observations.json`. The earlier `7f96af66f` run failed. These single-query traces establish neither a full tag chain after process death nor the later page-two fallback behavior.

### Cold restoration

For a separate cold trace, #191 supplies a launchable controlled host and driver. After its integration, run `pwsh -NoLogo -NoProfile -NonInteractive -File tools/session-restore/verify.ps1 -Serial $serial -Scenario All -ResultsDirectory $out`. `SessionRestoreActivity` (`net.exyz.app.sessionrestore`) launches Browse plus Search `fixture`. The `Search` scenario scrolls the results to capture an anchor; the separate `Draft` scenario appends `draft` in the visible field. On phones editing hides results, so these scenarios run separately. Each backgrounds, kills the process and resumes from Recents. Compare before and after UI hierarchies and task and PID evidence; cold requests are logged as `kind=search tags=fixture`. The instrumentation fixture above and its in-memory data do not survive process death. `StateRestorationTester` or Activity recreation alone does not prove this trace.

The baseline driver exercises one submitted query and draft. Later runs added page-two fallback, absent anchor and continuous-mode scenarios. The multi-entry tag chain remains a warm navigation test. Compare the first cold request and the restored visible IDs separately from Back, resize and Activity recreation.

The approved target preserves each entry's criteria, independent draft, pane and anchor, keeps a blank root draft on reselection and avoids submission writes on restore. Re-request the original paginated page, use page one if missing and the page top if only the anchor is missing. Avoid chasing pages in continuous mode. The inspected base already forwards changed-term filters and has an opening gate. Further return and restoration outcomes require device evidence; no performance measurement is inferred from this map.
