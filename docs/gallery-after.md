# GalleryApp after #153

[Before and baseline](gallery-before.md) · [Verification guide](verification.md)

The source map includes the route extraction after #203. The base contains #139 at `c5bb353`. Paths refer to `app/src/main/java/net/exyz/app`. The tables describe source behavior. The run ledger identifies the separate revisions that produced the measurements.

## Dependencies

```mermaid
flowchart TD
    A[MainActivity] --> C[AppContainer]
    A --> H[SiteSessionHost]
    A --> B[BackupRestoreViewModel and AppUpdateViewModel]
    H --> S[SiteSessionContainer and Site store]
    S --> P[SiteSession policy, identity, caches and Pool coordinator]
    C --> R[Settings, Room and DownloadCoordinator]
    C --> L[SiteLibraryRepositories]
    A --> G[GalleryApp]
    G --> B
    G --> N[AppNavigator and route registrations]
    G --> X[NavigationFrame and NavDisplay]
    X --> D
    G --> V[Site list ViewModels]
    G --> D[Saveable and ViewModel entry decorators]
    D --> E[Feature routes]
    N --> E
    V --> E
    E --> F[GalleryPageScaffold, GalleryResults and feature screens]
    E --> T[PostLists and PostBrowsingSequences]
    T --> V
    T --> P
    N --> J[PostVisitJournal]
    E -->|permitted presentation| J
    J -->|Visit| U[SubscriptionsViewModel]
    J -->|Visit| W[LibraryViewModel]
    E -->|settlement| W
    V --> P
    E --> P
    U --> L
    W --> L
    L --> R
    B --> R
```

GalleryApp owns the navigation table, Site-scoped models and actions that span entries. NavigationFrame hosts the drawer, rail, bottom bar and transition handling. GalleryPageScaffold supplies the shared header and insets. Each feature route observes its own data and connects its screen to the appropriate actions. PostDetailRoute consumes a successful opening from the journal and dispatches it to the independent History and subscription writers. The journal holds one pending route and has no repository dependency.

## Owners and lifetimes

| Owner | Creation and sharing | Restore, invalidation and release |
| --- | --- | --- |
| AppContainer, SettingsRepository, Room, DownloadCoordinator | App-level services supply Site libraries, settings, transfers and offline media. Site and Post ID identify a local work. Pool membership is separate from standalone selection. | Persisted settings, transfers and records outlive screens. Site change releases session work. Access to files is checked under the active policy. |
| MainActivity, SiteSessionHost, BackupRestoreViewModel, AppUpdateViewModel | Activity store retains host, Backup and update owners through recreation. The Activity supplies Site choice, consent, installer attachment and shared actions. | Finish clears the store and stops network monitoring. Durable recovery belongs to #151 and #152. Installer permission return and retry belong to the update owner. |
| SiteSessionContainer, SiteSession, GalleryAccountSession | Host creates one container and ViewModel store for the active Site. Entries share credentials, epoch, viewer generation, preferences, votes, overrides, gateways, Pool coordinator and bounded caches. | Same Site reuses the store. Switching clears owners, cancels work, releases caches and starts Browse. A new process reloads persisted inputs. A usable cached filter can permit reading while account and comment preferences still require confirmation. |
| AppNavigator and NavDisplay | GalleryApp remembers the navigator over one typed stack. Entry decorators supply saveable state and ViewModel stores. The Site-keyed stack saver serializes routes. | Cover retains entry state. Pop and replacement release removed keys. Main navigation resets to Browse plus the target, with blank Search reselection preserving the current entry. A process recreates owners from lightweight inputs. |
| Browse, Popular, Favorites, Pools | Site store retains FeedViewModel, PopularViewModel, FavoritesViewModel and PoolsViewModel. Controllers own sort, period, filter, query, requests and pages. | Activation resumes dirty work. Account and policy changes invalidate affected inputs. Results are volatile. Shared grid positions belong to the host composition. |
| SubscriptionsViewModel and SubscriptionsFeed | Site owner retains the selected artist, last presented rows, loaded lists by artist, suggestions and derived unread state. The repository owns membership and coverage. | The host saves the selected tag; the feed waits for membership to load before validating it. Actual leave marks the last presented eligible rows and clears selection. A result arriving while covered does not replace that presentation. Account refresh invalidates rows without a leave. Artist removal drops that record. Management UI is transient by model and epoch. |
| LibraryViewModel and SiteLibraryRepositories | Root acquisition uses the Site store. Room holds Post Bookmarks, Bookmark Folders, Browsing History, Pool Bookmarks and Reading Progress. Favorite overrides are a display projection. | BookmarkPostsState saves the folder filter only. Missing folders fall back to All on the list. Selection, move and deletion actions are transient. The picker is keyed by model and epoch and checks eligibility again on assignment. |
| Search entry | The route stores normalized terms, filters, sort, period and entry ID. Its FeedViewModel owns results, page, suggestions and account-scoped saved and recent searches. SearchScreen owns editable text, input mode and drawer. | A draft edit drives suggestions. A submission changes the route and feed together. SearchViewport saves page, Post anchor and offset. Pane visibility is entry-local. Cover retains state. Cold restore reloads criteria without adding recents. |
| PostBrowsingSequences and PostLists | Site store retains at most eight frozen openings. Search shares the displayed rows, History captures IDs. Live sources resolve through their original models. | Unreferenced openings are pruned. Epoch changes expire Search. Eviction or process death can remove neighbors. History requires current local membership. Every selection rechecks the pair and current policy. |
| Profile and Post | Profile entry owns its tab, both grids and upload models. PostDetailViewModel owns hydration, comments, Notes and vote attachment. The entry key combines entry ID with Post ID. | Profile registrations are scoped to account generation and live entry. Identity changes remove affected entries. Detail revalidates access and local media. Hidden content closes affected overlays. An eligible detail can survive loss of its sequence. |
| PostVisitJournal | Site ViewModel holds the latest deliberate opening. A matching first permitted presentation consumes it. The entry saves whether it has presented for Retry handling. | Abandonment, a different top route or a settled failure clears pending intent. Activity recreation can finish it. Process death drops it. Explicit Retry can arm an unseen failed detail once. |
| Pool detail and reader | PoolDetailViewModel belongs to its entry. The reader owns a composition scope, cache and pager keyed by route and epoch. The coordinator supplies verified order and batches. | Local fallback requires eligible downloads. Reader disposal cancels transient work. A guarded page settlement changes durable per-Pool progress. Back to detail leaves History alone. |
| Composition and chrome | NavigationFrame owns the drawer, bottom bar visibility and media scope. GalleryApp supplies the shared snackbar and cross-entry actions. Search, bookmark, subscription and Post routes manage their own transient controls. | Width and display changes select the surface. Epoch changes recreate sensitive UI. Disposal cancels composition effects. The Site-keyed Pool tab and epoch-keyed download filter use saveable state. |

## Events and effects

| Trigger | Effect and boundary |
| --- | --- |
| Composition commit and current route | GalleryApp publishes the active Search ID and retains pending intent only for the current detail. ActiveSearch tracks activation in each feed's VM scope. A covered Search can remain the reading origin. Equal IDs conflate. |
| Lifecycle collection and policy change | The host observes Site preferences, settings and epoch. Feature routes observe their own lists and policy. GalleryGrids follows page changes across destinations. GalleryResults derives loading, filtered, empty, error and paging actions. FeedViewModel cancels obsolete requests, resets account results, refreshes active work and defers covered work. Collection alone does not commit a Visit. |
| Stack, epoch and generation | Sequence pruning follows the stack and epoch. AccountTransition handles each current epoch once, dismisses stale controls and delegates stack changes to AppNavigator. A switch retains Search keys and removes covered detail and reader entries. Login return revalidates the target, rejects forbidden detail and never replays Favorite. |
| Search input, submission and restoration | SearchScreen synchronizes submitted text only in submitted mode. Text observation drives editing and suggestions. Same normalized terms update in place, changed terms push from a valid Search, and the first submission replaces a blank entry. Terms and advanced filters travel together. Entry creation submits new criteria or restores a saved page. Only submission adds nonblank recents. |
| Search presentation, scroll and disposal | SearchViewport presents the loaded page and maps an anchor to visible rows. Position observation tracks the current grid. Search disposal dismisses suggestions. Drawer openness clears focus and signals chrome, disposal clears that signal, and layout reports dual panes. Back can close the drawer before it pops a route. |
| Destination activation and list presentation | The reading destination activates the matching feed. Subscriptions ensures load on its destination and mirrors selection for restoration. Board period resets Popular scroll. FollowPage handles Browse and Favorites loading and page changes. Artist and loading changes reset subscription scroll. Grid observation and route or layout changes drive bottom bar visibility. |
| Grid tap, neighbor and related link | The host checks the current entry and epoch and executes navigation. GalleryResults and PostLists resolve openings, current membership and eligibility; Search and History freeze their order at opening. PostTraversal resolves the pair again at selection, including current History membership and newer Site cache metadata. Neighbor replaces the top. Related pushes or unwinds to the nearest match in the contiguous chain. Selecting the current Post does nothing. |
| Profile and detail | Stack changes prune profile registrations. Detail resolution or denial updates its originating tab. The presentation effect checks route, epoch, policy, revocation, hydration and local access before taking the Visit. A failed opening produces no write. Retry after an already presented detail only reloads. |
| Visit, artist switch, Back and Mark all | LibraryViewModel honors History settings. SubscriptionsViewModel records confirmed artist matches only for subscription-origin Visits, including related works outside the feed. Switching artists, popping the selected list or clearing its flow through main navigation uses the presented rows at departure. Cover and account invalidation do not count. Mark all uses eligible loaded rows across artists. Generation guards reject stale writes after resubscription. |
| Downloads, quick read and Pool | Download initialization sets readiness. Quick read resolves the requested bookmark under current access and clears the matching request on completion. Offline page resolution follows records and policy. Pool detail can reopen with local pages or refresh known bookmark order. These effects can rerun on re-entry. Only settlement writes Reading Progress. |
| Shared notices and commands | Site or epoch changes clear artist suggestions. Account errors and storage failures reach the snackbar. About dismisses redundant update notices. Backup and update actions delegate to Activity owners. Local bookmarks, remote favorites, votes, Notes and transfers use separate writers. |

## Change locality

- Add a destination through `ui/navigation/Destination`, `AppRoute`, `AppNavigator` and GalleryApp registration and chrome. Add a feature screen and model. Extend `GalleryPageUi` only for a gallery page with display settings.
- Add a browsing source through `PostDetailSource`, its opening context, `AppNavigator.hasLiveOrigin` and `ui/gallery/PostTraversal`. The source model supplies membership. Use `PostBrowsingSequences` only for frozen order. A new origin needs an explicit decision about subscription reads.
- Change Search criteria in `state/gallery/SearchQuery`, `GalleryFeed`, `FeedViewModel` and the Search controls. Change route serialization only for new saved inputs. Shared eligibility belongs to the Site policy and `passesContentFilter`. Check lists, detail, downloads and Pool consumers together.
- Change paging in the relevant feed or destination model and its `GalleryResults` presenter. Search restoration also touches `SearchViewport`. Popular has a calendar and no page controls. Neither History recency nor Pool settlement controls feed pagination.
- Change read eligibility in `SubscriptionsViewModel` and `model/ArtistSubscription`. Change coverage storage in `ArtistSubscriptionRepository`, Room migrations and Backup compatibility together. A History setting belongs to `BrowsingHistoryRecorder`. A Pool progress change belongs to the settlement path.

Entry-local Search viewport and pane state replace the shared grid and pane. Normalized submissions update the route directly. Draft editing remains in SearchScreen. Opening-time History order lives with its browsing sequence, and subscription writes follow confirmed Visits. `PostLists` resolves History, Bookmark and subscription openings and delegates live neighbors; `GalleryResults` resolves its own openings. The frozen cache keeps a Search refresh from rewriting its opening. SearchViewport decides whether entry creation restores or submits, retains a moved anchor when the original page disappears, and clears its continuous restoration restriction on a new submission. The host still coordinates cross-screen navigation and presentation gates. Root collection remains a possible source of recomposition. No frame or recomposition measurements were taken.

Review kept the existing lightweight source context and Search criteria instead of introducing new route hierarchies or wrappers solely to remove repeated arguments. The two small identity experiments remain independent measurements. List-specific presentation and paging stay with their existing owners; eligibility at selection uses the current Site cache and policy. Merge retains the write identity of existing subscription memberships, while Replace creates new identities, so an already captured Visit survives Merge but cannot cross Replace or resubscription. The Profile bookmark picker retains the upload owner for both display and confirmation. A downloaded detail returning from Login waits for the remote revalidation result.

The process driver now compares actual Room History, subscription coverage, Bookmark Folder membership and Reading Progress before save, at cold startup, after redisplay and after Back. It checks expected origin deletion separately, verifies the deliberate 103 History change without unrelated changes, and fails on retained transient actions or wrong neighbor availability. Added moved-anchor and continuous-resubmission scenarios require a fresh device replay; earlier process reports below do not establish their results or validate the stronger assertions.

## Reader journeys

The [baseline](gallery-before.md) used the same controlled Site inputs. The comparisons below reference `baselineF`, `wave4` and `restoreW4` unless noted. A preserved result describes an observed behavior. A correction describes an approved change with its test or trace. The run ledger records failures separately.

| #153 group | Preserved behavior and corrections |
| --- | --- |
| 1 | SearchJourneyTest returned through 409, bear, 153 and fox. After Back, 401 → 409 and 141 → 153 are the corrected visible anchors. Wide bear stays closed, first fox retains `first draft`, and blank reselection keeps `blank draft`. |
| 2 | The fox → bear → fox trace keeps independent entry inputs. PostNavigationCharacterizationTest exercised duplicate 11 and nearest unwind. The final History order changed from 13,12,11 to 11@1005,13@1004,12@1002. Owner release was measured separately in the key experiments. |
| 3 | Padded fox plus score 10 first produced 101, score 20 produced 201 and score alone produced 301. Same-term edits stayed on one Back step. Pending policy held the request. SearchJourneyTest also checks ranking period and changed terms in the first request. |
| 4 | Search previously offered neither neighbor. PostNavigationCharacterizationTest now checks frozen order, related Posts inside and outside the range, page edges and continuous accumulation. Browse, Popular, Favorites and artist traversal follow live membership. Downloads remain standalone. |
| 5 | Moving a neighbor changed the folder range. Moving 11 out removed its neighbors. Deletion previously restored Next. Both controls now stay disabled after deletion and restoration. BookmarkFolderJourneyTest also checks the distinct All order and independent Favorite and Pool records. |
| 6 | History traversal retained opening order across recency changes. Re-selecting the current Post and Back preserved timestamps. Explicit unwind now moved 11 to 1004 ahead of 12 at 1003. |
| 7 | SubscriptionSessionJourneyTest kept alpha and beta at baseline 50 with individual reads for shared 103. Login and tag cover retained the selected list and 39 unread across artists on return. Related 104 credited matching artists. Departure during refresh included 63–99, 101 and 103 for alpha. Hidden 107, buffered 60–62 and late 901 stayed outside that write. Mark all and partial loading have separate cases. |
| 8 | The held e621 tag response could not replace Blep Browse. The old cache lost 103 and 901. Opening 103 on Blep wrote Blep History independently of e621. |
| 9 | SubscriptionSessionJourneyTest released old account results after replacement 702 and checked sign-out, Login and denied return. Covered detail disappeared while the artist and tag input survived. CommunityNavigationTest checks that `user_id:17 score:>=5` precedes explicit `blue fox score:>=5` and `second recent` survives the automatic request. The wave3 timeout did not recur in wave4 or join203. |
| 10 | Hidden-before-visible, missing and abandoned openings left records empty. Media failure after display retained the Visit. Policy changes withheld detail and overlays. PostPredictiveBackCharacterizationTest canceled at half progress before committing Back. Pool 42 settled 11 and returning preserved History and progress. |
| 11 | Compose re-entry, Activity recreation and cold restoration have separate checks. A pending Activity opening completed once. Cold restoration dropped pending intent, preserved completed records and disabled expired Search neighbors. See the retained-task traces below. |
| 12 | SearchJourneyTest used 390 × 800 and 1080 × 720 dp, both resize directions, dual panes, drawer Back and canceled predictive dispatch. The last draft survived cancellation. The navigation drawer was already open. The separate detail preview checks the visible detail and durable records. |

For #150, explicit credential replacement and Backup renewal have different contracts. `SiteSessionTest.rotateKey` checks same-identity Backup renewal with unchanged epoch, cached Post and favorite override and refreshed preferences. The explicit switch test releases a stale response after changing credentials even with the same username. #139 and #149 share Pool selection and settlement through existing owners. #151 reconciles partial Backup commits. #152 owns update handoff. The update smoke is a separate check from the reader path.

## Retained tasks and persistence

`restoreW4` ran `session-All` at `1b6fe59176474c7f68f33bfe9bf45cf7e2bbde07`. All 14 scenario files reported changed PIDs, matching pre-kill and pre-composition records and `sameAfterRedisplay=true`. The driver backgrounds the fixture, kills the process and resumes the same task from Recents. The saved-state byte counts are individual observations, not a bound on arbitrary stack depth.

| Scenario | Task and PID change | Observation |
| --- | --- | --- |
| Completed | 1413, 28743 → 28987 | Activity recreation first retained 103. Cold detail requested 103 with neither neighbor. History timestamp 1798648047894 survived until deliberate reopening at 1798648072185. Saved state 9196 bytes. |
| Pending | 1414, 29203 → 29346 | Cold request for 999, empty History until deliberate opening of 103. |
| Search and Draft | 1415, 29536 → 29703 and 1416, 29833 → 30019 | `fixture` page one restored 106 and separately `fixturedraft`. Saved states 6332 and 6456 bytes. |
| SearchPage | 1417, 30126 → 30336 | Page two returned 205 at the same bounds. Saved state 6332 bytes. |
| MissingPage and MissingAnchor | 1418, 30466 → 30675 and 1419, 30809 → 31018 | Both first requested page two. Missing page returned 103, missing anchor returned 223. Recents stayed `[sentinel, fixture]`. |
| Continuous | 1420, 31148 → 31317 | Page one returned 106. Saved state 6328 bytes. |
| Folder and DeletedFolder | 1421, 31459 → 31672 and 1422, 31833 → 32045 | Valid selection retained Next. Deletion disabled both controls. |
| Artist and DeletedArtist | 1423, 32209 → 32423 and 1424, 32585 → 395 | Valid artist retained Next. Deletion disabled both and returned to All. Remaining beta coverage and History survived Back. |
| Temporary and DeleteDialog | 1425, 813 → 1322 and 1426, 1562 → 1902 | Transient actions cleared. |

`AppDatabaseMigrationTest` opened a real v10 file, inherited 321, wrote 322 and 324 and reopened on v11. The separate `SubscriptionReadBadgeTest` used baseline 100 and real v1 files with Room reopen and policy relaxation. Old export and old re-export each showed 101,102,103 as new. The new export with reads 101 and 103 showed only 102. None showed a badge for 99. The old codec at `9bf15449` read the new file, ignored the optional IDs and re-exported baseline 100. Its local test driver was uncommitted. The first read attempt stopped at source integrity, then the successful run checked both decodes. Older builds lose individual coverage on re-export but keep 102 unread.

`BackupRestoreCoordinatorTest` checked Merge with local 102 yielding 101,102,103 and Replace yielding 101,103. A failed History restore followed by a new local read of 104 and Retry retained 104. Omitted categories and Sites preserved local coverage. The coordinator tests use a controlled store. The device badge cases exercise real storage and the v1 payload. The encrypted envelope remains the existing Backup boundary.

## Executable comparisons

The two entry experiments use a small NavDisplay with the real decorators and a saveable-state Parcel. They compare keys under the same edits and simulated restoration. They do not measure Android process death or device frame times.

- `SearchEntryIdentityExperimentTest` in `wave2a` showed query keys reused owner 1 and draft 1 for the second fox. Editing it returned draft 2 to the first fox. Entry keys created three independent owners and returned draft 1. After restoration, popping released owners 4 and 5 while 6 remained. Query versus entry keys used 2076 versus 2652 bytes with an anchor and 8588 versus 12420 bytes with 400 IDs per entry. Use entry identity and a compact viewport.
- `PostEntryIdentityExperimentTest` in `baselineF` measured 2596 bytes for visit alone and 2620 for Post plus visit. Replacing 11 with 13 retained count 1 with visit alone and reset it to 0 with the composite key. The composite trace released six of seven owners after restoration and pops, retaining the first. Use the composite key to avoid transferring detail state to a neighbor.
- In the same experiment, changing 11,12,13 to 11,13,12 gave Next 13 for live order and 12 for frozen order, including simulated restoration. Losing the source disabled both. The measures were 748 and 824 bytes for three IDs. Production keeps frozen openings in a bounded Site cache and saves only a token. Cold loss sacrifices neighbors to avoid serializing an unbounded list.
- `192/representation.json` contains the executable SQLite 3.53.1 comparison. Both representations preserved only 102 as new after reopen. At 2, 200, 2000 and 10000 reads, median whole-record reads in microseconds were 8, 78, 825, 3746 for rows and 2, 15, 115, 759 for CSV. Single additions were 4, 2, 5, 11 versus 4, 28, 212, 1477. At 10000 IDs file growth was 462848 versus 90112 bytes. These are 21 desktop samples with savepoint rollback, one artist and no commit cost. CSV keeps the existing artist row and compact bulk reads. Each addition rewrites the set. Long-lived subscriptions can accumulate large records, so sustained single-write workloads favor indexed rows. No Android latency conclusion follows.

## Run ledger

Evidence paths are relative to `.tools/verify-evidence/v53` in the integration checkout. Read each `summary.json` with its XML or instrumentation transcript. The counts are per invocation. All listed Android and JVM runs had zero skips. The device summaries identify the integration emulator by serial. Use the isolated English API 35 x86_64 emulator procedure for replay. The process drivers report scenarios separately from JUnit.

| Evidence | Revision | Results |
| --- | --- | --- |
| baselineF | be106403f | Android 41 passed. SearchJourneyTest, PostNavigationCharacterizationTest, PostPredictiveBackCharacterizationTest, PostEntryIdentityExperimentTest and SubscriptionSessionJourneyTest. |
| 192-integrated | de5e2aa74 | JVM 133 and Android 22 passed, including real AppDatabaseMigrationTest, SubscriptionReadBadgeTest and SubscriptionSessionJourneyTest. |
| 193-integrated | a9b05769d | JVM 93, Android badges 2, BackupSmoke 30 and BackupProcess 2 passed. Backup force-stop changed PID 13828 → 13873. |
| wave1 → wave1a | cf8fc256d → aef83d121 | JVM 105 each. Android 33 passed and 3 failed initially, including initialization, filters alone and Mark all. The next run passed 57. |
| wave2 → wave2a | a2e50fb78 → 3af0e30ae | JVM 167. Android 75 passed and one failed on Activity recreation. Focused Search replay passed 12. |
| wave3 → wave3a | 177317be7 → abdb8f7f4 | JVM 201. Android 79, 9 and 65 passed in separate runs, each with one failure in `switchingAccountUnderPostKeepsSubmittedFiltersUntilExplicitSearch`. |
| wave4 | 1b6fe5917 | JVM 224. Android 101 passed and one failed in `leavingSelectedArtistUpdatesWatermarkWhileBackgroundReloadPreservesHistoryAndProgress`. The earlier CommunityNavigationTest failure did not recur in this run. |
| 199c-integrated | ea122be2a | DestinationViewModelsTest 27 JVM and DestinationRefreshTest 11 Android passed. This focused run covers the wave4 failure. |
| join203 | ea122be2a | SessionSmoke 52, PoolSmoke 62, BackupSmoke 30 and BackupProcess 2 passed on the isolated API 35 x86_64 emulator, with zero skips. Pool retained-task Guest, Changed, Eligible and Denied all passed. |

Each Pool process run retained its task through a PID change. The verifier compared Room before redisplay and after automatic recovery and Retry. The permitted paths also recorded a deliberate Previous settlement. These tests exercise the Pool fixture and current policy. The revisions in this table precede the #203 Visit storage change.

| Pool recovery | Task | PID change | Last Room position in Pool 42 |
| --- | --- | --- | --- |
| Guest | 1737 | 4198 → 4512 | 11 |
| Changed | 1738 | 4826 → 5146 | 11 |
| Eligible | 1739 | 5457 → 5765 | 11 |
| Denied | 1740 | 6063 → 6370 | 12 |

### Failure evidence

The original folder deletion, Search anchor and unwind traces above contradict the post-change assertions. At `193/20261230-134910-4783204-35628-Jvm`, `BackupCodecTest.individualReadsRoundTripWithoutAdvancingTheLegacyBaselineOrExportingMembership` expected 103 and 101 and decoded an empty set at baseline 100. The integrated #193 run subsequently passed. These cases distinguish preserving gaps from simply leaving the baseline unchanged.

The device upgrade and Backup examples are complementary. `ArtistSubscriptionRepositoryTest` also exercises removal and re-addition. A fresh alpha record has no baseline or individual reads, while beta retains 103 and 104. `AppDatabaseMigrationTest` aborts a collaboration update in Room and checks the transaction rolls back before both artists succeed together on retry. Atomicity within one subscription update is independent of the History writer.

At `203/red/20261230-165731-8680807-12212-Android` a real SQLite trigger rejected the History insert for 103. `SubscriptionSessionJourneyTest` passed 29 cases with one failure and zero skips. Compose timed out waiting for the error notice and reported `SQLiteConstraintException` with `SQLITE_CONSTRAINT_TRIGGER`. A `finally` around the call to launch a write cannot catch a failure in that coroutine. LibraryViewModel now reports SQLite and I/O failures from the Visit write through the shared notice host. The subscription write runs independently. Neither writer automatically retries the failed operation.

The focused `203/green` replay at `54b6c629521323c7be74e4dd309aed0cc0c3a87c` passed all 30 `SubscriptionSessionJourneyTest` cases on an isolated, signed-out API 35 x86_64 emulator. `Ticket97ViewModelsTest` and `BrowsingHistoryRepositoryTest` passed 51 JVM cases. Both reports show zero skips and a dirty checkout because the documentation was in progress. The first ovnfs Rust build failed during linking. The focused APK pair was assembled together using the unchanged integration x86_64 JNI library and `-x :app:buildRust`, then installed through `verify.ps1 -ApkDirectory`. This checks the Android changes without certifying a fresh native build.

Rejecting the History insert left History empty and credited both alpha and beta for 103. Rejecting the subscription update instead left both records unread and History at 1001. After removing each trigger, a deliberate reopening wrote 103 at 1002 with both artists credited. In the separate Retry trace an unseen missing 90 produced no records. Explicit Retry succeeded at 1001, hiding and revealing it preserved that timestamp, and opening 11 produced 1002. Both individual IDs were read and Pool progress stayed empty.

## Replaying the checks

Use the [isolated device procedure](verification.md) and the same APK pair for the smoke groups. Set `$serial` to the reserved emulator and `$out` to an ignored evidence directory. Record the full revision, dirty flags, device, passing and skipped cases and failures for each run. Keep the process observations and phase transcripts alongside the summaries.

```powershell
. E:/code/exyz/.tools/env.ps1
$verify = './tools/verify.ps1'
pwsh -NoLogo -NoProfile -NonInteractive -File $verify -Jvm AppNavigatorTest,DestinationViewModelsTest,Ticket97ViewModelsTest,SiteSessionTest,SiteSessionHostTest,GalleryAccountSessionTest,SubscriptionsFeedTest,ArtistSubscriptionTest,ArtistSubscriptionRepositoryTest,BrowsingHistoryRepositoryTest,BookmarkRepositoryTest,SearchQueryTest,AppDatabaseMigrationTest,BackupCodecTest,BackupRestoreCoordinatorTest,BackupRestorePlanTest,BackupReconciliationTest,PoolSessionCoordinatorTest,PoolBookmarkReadingTest -ResultsDirectory $out
pwsh -NoLogo -NoProfile -NonInteractive -File $verify -Android SearchJourneyTest,PostNavigationCharacterizationTest,PostPredictiveBackCharacterizationTest,SubscriptionSessionJourneyTest,SubscriptionReadBadgeTest,BookmarkFolderJourneyTest,CommunityNavigationTest,DestinationRefreshTest,PolicyVisibilityTest,AppDatabaseMigrationTest,PostEntryIdentityExperimentTest,SearchEntryIdentityExperimentTest -Serial $serial -ResultsDirectory $out
pwsh -NoLogo -NoProfile -NonInteractive -File tools/session-restore/verify.ps1 -Serial $serial -Scenario All -ResultsDirectory $out
pwsh -NoLogo -NoProfile -NonInteractive -File $verify -SessionSmoke -Serial $serial -ResultsDirectory $out
pwsh -NoLogo -NoProfile -NonInteractive -File $verify -PoolSmoke -Serial $serial -ResultsDirectory $out
pwsh -NoLogo -NoProfile -NonInteractive -File $verify -BackupSmoke -Serial $serial -ResultsDirectory $out
pwsh -NoLogo -NoProfile -NonInteractive -File tools/backup-restore/verify.ps1 -Serial $serial -ResultsDirectory $out
pwsh -NoLogo -NoProfile -NonInteractive -File tools/pool-restore/verify.ps1 -Serial $serial -ResultsDirectory $out
foreach ($policy in 'Changed','Eligible','Denied') {
    pwsh -NoLogo -NoProfile -NonInteractive -File tools/pool-restore/verify.ps1 -Serial $serial -Policy $policy -ResultsDirectory $out
    if ($LASTEXITCODE) { throw "Pool recovery failed for $policy" }
}
pwsh -NoLogo -NoProfile -NonInteractive -File $verify -UpdateSmoke -Serial $serial -ResultsDirectory $out
pwsh -NoLogo -NoProfile -NonInteractive -File tools/update-restore/verify.ps1 -Serial $serial -ResultsDirectory $out
pwsh -NoLogo -NoProfile -NonInteractive -File $verify -Lint -ResultsDirectory $out
```

The logical window tests and direct navigation dispatch leave physical rotation and OS edge gestures unmeasured. The retained-task fixture exercises a single Search and controlled detail, folder and artist scenarios. A multi-entry tag chain after process death, launcher consent, arbitrary stack depth and cache pressure remain outside those observations. The fresh Session, Pool and Backup integration reports are listed above. Update smoke and a full twelve-group replay on the final revision remain separate checks. Earlier passes apply only to the revisions listed above.
