# Research: Jetpack Navigation 3 Compatibility with Compose BOM 2026.12 and Predictive Back

- **Ticket**: [Research Jetpack Navigation 3 compatibility with Compose BOM 2026.12 and predictive back](https://github.com/amibas/exyz/issues/84)
- **Map**: [Android Client Reliability and Structural Evolution](https://github.com/amibas/exyz/issues/83)
- **Date**: 2026-12-26
- **Exyz baseline**: `compileSdk = 37` (minor 1), `minSdk = 26`, `targetSdk = 37`, AGP `9.5.3`, Kotlin `2.5.0`, Compose BOM `2026.12.00`, `androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1`, `androidx.window:window-core:1.5.1`, `kotlinx-serialization-json:1.9.0`, `android:enableOnBackInvokedCallback="true"`.

---

## 1. Published Artifacts & Version Compatibility

Checked directly against Google Maven (`dl.google.com/dl/android/maven2/.../maven-metadata.xml`) and the official AndroidX release notes on 2026-12-26:

| Artifact | Latest Stable | Latest Preview | Compatibility Notes |
| --- | --- | --- | --- |
| `androidx.navigation3:navigation3-runtime` | **`1.2.2`** | `1.3.0-alpha07` | Stable since `1.0.0`; `1.2.x` targets Compose `1.10+` (`compileSdk >= 36`) — fully compatible with Exyz's Compose BOM `2026.12.00` and `compileSdk = 37`. |
| `androidx.navigation3:navigation3-ui` | **`1.2.2`** | `1.3.0-alpha07` | Provides `NavDisplay`, `Scene`, `SceneStrategy`, `NavigationBackHandler`, and predictive-back integration. |
| `androidx.lifecycle:lifecycle-viewmodel-navigation3` | **`2.11.1`** | `2.12.0-rc01` | Exact version match with Exyz's existing `lifecycle-runtime-compose:2.11.1` and `lifecycle-viewmodel-ktx:2.11.1`. |
| `androidx.compose.material3.adaptive:adaptive-navigation3` | **`1.3.0`** | `1.4.0-alpha03` | Optional; provides Material 3 Adaptive `ListDetailSceneStrategy` and `SupportingPaneSceneStrategy`. |

**Sources**:
- [Google Maven: `navigation3-runtime`](https://dl.google.com/dl/android/maven2/androidx/navigation3/navigation3-runtime/maven-metadata.xml)
- [Google Maven: `lifecycle-viewmodel-navigation3`](https://dl.google.com/dl/android/maven2/androidx/lifecycle/lifecycle-viewmodel-navigation3/maven-metadata.xml)
- [Google Maven: `adaptive-navigation3`](https://dl.google.com/dl/android/maven2/androidx/compose/material3/adaptive/adaptive-navigation3/maven-metadata.xml)
- [AndroidX Navigation 3 Release Notes](https://developer.android.com/jetpack/androidx/releases/navigation3)

**Stability note**: Stay on stable **`1.2.2`** (with `lifecycle-viewmodel-navigation3:2.11.1`). Preview `1.3.0-alpha07` (Dec 16, 2026) just introduced source-breaking `NavDisplay` overload changes around `predictivePopTransformSpec` (`b/561731740`).

---

## 2. Back-Stack Ownership & State Restoration

### How Navigation 3 models state
- Navigation 3 makes the app own the back stack directly via `NavBackStack<T : NavKey>` (a `MutableList<T>` + Compose `StateObject`) created with `rememberNavBackStack(...)`, serialized via `NavBackStackSerializer` and `kotlinx.serialization` (already in Exyz via `org.jetbrains.kotlin.plugin.serialization:2.5.0` and `kotlinx-serialization-json:1.9.0`).
- Every key implements `NavKey` and is marked `@Serializable`. Since Navigation 3 `1.2.0`, `NavEntry.contentKey` defaults to a composite of `key.toString()` and `key::class.toString()`, avoiding collisions between `data object` keys with the same simple name.
- `rememberSaveableStateHolderNavEntryDecorator()` preserves Compose UI state (e.g., `LazyGridState` scroll positions) per back-stack entry automatically across configuration changes and process death.

### Impact on Exyz's current `GalleryApp.kt` (1,583 lines)
Currently `GalleryApp.kt` tracks navigation via ~15 parallel state variables:
- Saveable: `primary` (`Destination`), `settingsSection`, `galleryPage`, `searchSidePaneVisible`, `manageSubscriptions`, `about`, `opened: Long?`
- Non-saveable (lost on process death): `openedExternal: Post?`, `historyDetailOrder: List<Long>?`, `openPoolId`, `openPoolStartPost`, `openPoolDetail: PoolSummary?`, `poolDetailIsSnapshot`, `relatedStack: List<Post>`, `searchHistory: SnapshotStateList<SearchHistoryEntry>`, `pendingSearchRestore`

Under either Navigation 3 (`NavKey`) or a custom typed stack (`List<Route>`), **passing full `Post` or `PoolSummary` payloads inside route keys is an anti-pattern** (bloats `SavedState` Bundle and hits `TransactionTooLargeException`). Keys should carry lightweight `@Serializable` identifiers (e.g., `PostDetail(postId: Long, source: ...)`, `PoolDetail(poolId: Long)`, `PoolReader(poolId: Long, startPostId: Long?)`), backed by in-memory cache/repository hydration when available.

**Sources**:
- [`NavBackStack` API Reference](https://developer.android.com/reference/kotlin/androidx/navigation3/runtime/NavBackStack)
- [Save and Manage Navigation State — Navigation 3](https://developer.android.com/guide/navigation/navigation-3/save-state)
- Exyz: `app/src/main/java/net/exyz/app/ui/GalleryApp.kt`

---

## 3. Adaptive Two-Pane Layouts & Predictive Back

### Predictive back: Navigation 3 vs Exyz's `PredictivePage`
- Exyz's `PredictivePage.kt` (56 lines) wraps a single overlay composable with `PredictiveBackHandler`, scaling (`0.88f`–`1f`) and translating (`15%` width) the foreground page while conditionally rendering a manually passed `preview: @Composable () -> Unit` underneath. Because navigation is spread across independent `if`/`when` flags in `GalleryApp.kt`, every overlay layer has to manually wire its own `PredictivePage`, `BackHandler`, and preview fallback.
- Navigation 3 `1.2.0+` integrates predictive back natively into `NavDisplay` via `NavigationBackHandler` and `rememberNavigationEventState`, automatically previewing the actual previous `Scene`/`NavEntry` on the back stack and handling mid-flight predictive back gestures during forward animations. Custom enter/exit/predictive-pop transitions can be configured globally on `NavDisplay` or per-destination via `NavEntry` metadata.

### Adaptive layouts (`AdaptiveLayout.kt`) & `SceneStrategy`
- Exyz currently computes `AdaptiveLayout(windowSize)` using `WindowSizeClass.BREAKPOINTS_V2` (`androidx.window:window-core:1.5.1`) with two boolean flags:
  - `useNavigationRail`: landscape + medium width & medium height
  - `usesTwoPaneLayout(contentWidth)`: landscape + `contentWidth >= 720.dp` (used for search dual-pane and artwork two-pane detail).
- Navigation 3's `Scene` / `SceneStrategy` API renders multiple back-stack entries simultaneously (e.g., `ListDetailSceneStrategy` or a lightweight custom `TwoPaneSceneStrategy` keyed off Exyz's existing `AdaptiveLayout` breakpoints). Note that Exyz's search dual-pane (`searchSidePaneVisible` toggleable filter/tag pane beside results) is an *intra-destination* adaptive split rather than two separate back-stack entries, so adopting Navigation 3 does **not** force rewriting intra-screen dual-pane layouts into `ListDetailScene` unless desired (e.g., Browse/Pool list + Detail side-by-side).

**Sources**:
- [Create Custom Layouts Using Scenes — Navigation 3](https://developer.android.com/guide/navigation/navigation-3/custom-layouts)
- [List-Detail Scene Recipe](https://developer.android.com/guide/navigation/navigation-3/recipes/scenes-listdetail)
- [Navigation 3 `1.2.0` Release Notes — Predictive Back](https://developer.android.com/jetpack/androidx/releases/navigation3)
- Exyz: `app/src/main/java/net/exyz/app/ui/navigation/PredictivePage.kt`, `app/src/main/java/net/exyz/app/ui/AdaptiveLayout.kt`

---

## 4. Per-Site `ViewModelStore` Scoping & `SiteTransition`

- In `MainActivity.kt`, `SiteTransition` cross-fades across **Site** switches inside `key(displayed.id)`, and `GallerySession : ViewModel()` owns an explicit `ViewModelStore` that calls `store.clear()` whenever the active **Site** changes.
- In `androidx.lifecycle:lifecycle-viewmodel-navigation3:2.11.1`, `rememberViewModelStoreNavEntryDecorator` accepts a hoisted `ViewModelStoreProvider` (or binds to the enclosing `LocalViewModelStoreOwner`).
- **Clean integration pattern**: Provide a per-**Site** `ViewModelStoreOwner` (owned by `GallerySession` / `SiteSessionContainer`) via `CompositionLocalProvider(LocalViewModelStoreOwner provides siteOwner)` inside `key(displayed.id)`! When `site` changes and `GallerySession.clear()` runs, every destination-scoped `ViewModel` created by `rememberViewModelStoreNavEntryDecorator` is cleared atomically alongside the **Site** session, and `NavBackStack` inside `key(displayed.id)` resets cleanly to the new **Site**'s root (`Browse`).
- **Gotcha to watch**: In `Navigation 3` `1.2.2`, `NavEntryDecorator.onPop` has a fixed edge case in `1.3.0-alpha07` (`Icc109`: popping an entry in the same frame `NavDisplay` leaves composition). Relying on the per-**Site** `ViewModelStore.clear()` on **Site** switch avoids depending on `onPop` during **Site** teardown.

**Sources**:
- [AndroidX Lifecycle Release Notes — `rememberViewModelStoreNavEntryDecorator` + `ViewModelStoreProvider`](https://developer.android.com/jetpack/androidx/releases/lifecycle)
- [`rememberViewModelStoreNavEntryDecorator` API Reference](https://developer.android.com/reference/kotlin/androidx/lifecycle/viewmodel/navigation3/rememberViewModelStoreNavEntryDecorator.composable)
- Exyz: `app/src/main/java/net/exyz/app/MainActivity.kt`

---

## 5. Option Comparison: Navigation 3 (`1.2.2`) vs Custom Typed `NavStack<Route>`

| Dimension | Jetpack Navigation 3 (`1.2.2` + `lifecycle-viewmodel-navigation3:2.11.1`) | Custom Typed `NavStack<Route>` + `PredictivePage` |
| --- | --- | --- |
| **Dependencies** | +2 small AndroidX libs (`navigation3-runtime`, `navigation3-ui`) + `lifecycle-viewmodel-navigation3` (same `2.11.1` line); `adaptive-navigation3` optional. | Zero new dependencies. |
| **Type safety & serialization** | `@Serializable` `NavKey` + `rememberNavBackStack` built-in. | Custom `Saver` + `@Serializable` sealed `Route` hierarchy (~80–120 LOC). |
| **Per-entry `ViewModelStore` scoping** | Built-in via `rememberViewModelStoreNavEntryDecorator` (directly unlocks `GalleryViewModel` decomposition!). | Must hand-roll per-entry `ViewModelStore` registry, cleanup on pop, and config-change retention (~150–250 LOC, easy to leak). |
| **Per-entry Compose state (`SaveableStateHolder`)** | Built-in via `rememberSaveableStateHolderNavEntryDecorator`. | Must wire `SaveableStateHolder` manually and purge popped keys. |
| **Predictive back** | Native `NavDisplay` + `NavigationBackHandler` with real underlying-entry rendering and mid-flight animation support. | Existing `PredictivePage` (56 LOC) works for simple stack pops if rendering `stack[lastIndex - 1]` underneath, but lacks scene-level & mid-flight coordination. |
| **Multi-back-stack tabs (`Browse` / `Search` / `Popular` / rail)** | Supported via top-level tab map of `NavBackStack`s (official recipe). | Equally straightforward with a map of lists. |
| **Future list-detail / adaptive scenes** | First-class `SceneStrategy` API if/when tablet list-detail is added. | Requires custom container layout branching. |
| **Risk / Lock-in** | Low: you own the `NavBackStack` list directly (no opaque `NavController` graph XML/string routes), so migration away is easy. | Zero library risk, but higher ongoing maintenance for VM/state scoping. |

---

## 6. Recommendation for [Android Client Reliability and Structural Evolution](https://github.com/amibas/exyz/issues/83)

Adopt **Jetpack Navigation 3 (`1.2.2`) + `lifecycle-viewmodel-navigation3` (`2.11.1`)** (without requiring `adaptive-navigation3` upfront unless list-detail scenes are explicitly scoped in) over a hand-rolled stack:

1. Because decomposing `GalleryViewModel` (1,238 lines) into destination-scoped ViewModels is part of this same effort, `rememberViewModelStoreNavEntryDecorator` + `rememberSaveableStateHolderNavEntryDecorator` directly eliminates ~200 lines of subtle lifecycle/state-retention boilerplate that a custom stack would have to reimplement.
2. Navigation 3 `1.2.2` is stable, matches Exyz's existing `lifecycle` (`2.11.1`), Compose BOM (`2026.12.00`), Kotlin (`2.5.0`), and `kotlinx-serialization-json` (`1.9.0`) stack, and keeps back-stack ownership in plain Kotlin (`NavBackStack<AppRoute>`) so pure-JVM route-logic tests remain trivial.
3. Keep `NavKey` route arguments strictly lightweight (IDs/enum/query strings) and scope the `ViewModelStoreOwner` per **Site** inside `SiteTransition`'s `key(displayed.id)` so **Site** switches cleanly tear down all destination ViewModels and reset the stack.
