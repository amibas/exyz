# Private Download Storage as Default

Store new downloads in app-private external storage (`Download/Exyz/`) with a `.nomedia` marker by default so downloaded media never appears in Android gallery apps, while keeping existing `Public Storage` options available in Download Settings and preserving already-persisted settings for upgrading users.

## Considered Options

- **Storage Access Framework (SAF) user-picked directory + `.nomedia`**: Files survive app uninstall and stay visible to file managers without appearing in galleries, but requires replacing Android's `DownloadManager` with a custom foreground/WorkManager downloader and forces a one-time folder-picker permission flow before first download.
- **Public `Downloads`/`Pictures`/`Movies` with `.nomedia`**: Not viable on Android 11+ (`targetSdk = 35`) because Scoped Storage prevents apps from reliably creating `.nomedia` in shared media directories and MediaStore indexes public media by default.
- **One-time migration of existing users to Private Storage**: Rejected because upgrading users who rely on finding downloads in public folders or external file managers should opt in explicitly via Download Settings rather than having their save destination silently moved.

## Consequences

- Downloads in **Private Storage** require zero runtime storage permissions, are invisible to system gallery apps, and support nested `singles/` and `pools/` directories natively through `DownloadManager`.
- Files in **Private Storage** are deleted by Android if the app is uninstalled and are hidden from most Android 11+ file managers; the app mitigates this by offering Share and non-destructive Export to Public Storage actions for both Singles and Pools, plus the ability to switch back to Public Storage in settings.
- Existing users whose settings were already persisted before this change keep their configured `Public Storage` location until they change it in Download Settings.
