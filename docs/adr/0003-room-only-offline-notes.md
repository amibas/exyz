# Store Offline Notes in Room Rather Than Disk Sidecar Files

Persist offline **Notes** fetched during downloads—together with the original **Post** dimensions (`width`, `height`) and `hasNotes` flag needed for coordinate projection—exclusively in the app's Room database rather than writing `.notes.json` sidecar files next to downloaded media. This keeps both **Private Storage** and **Public Storage** download folders strictly media-only and gives both locations identical offline **Note** behavior.

## Considered Options

- **Write `.notes.json` sidecar files beside each downloaded image**: Makes note data inspectable outside Exyz and portable if users copy raw download folders, but clutters public `Download`/`Pictures`/`Movies` directories, triggers MediaStore/Scoped Storage cleanup complications on Android 11+, and diverges between Private and Public export paths.
- **Fetch Notes only online with no offline persistence**: Simpler storage, but leaves downloaded comics and translated **Pools** unreadable offline.

## Consequences

- Deleting a single or **Pool** download cleans up its offline **Notes** atomically inside Room without extra filesystem or MediaStore deletion logic.
- Exporting or sharing downloaded media from **Private Storage** continues to emit clean image/video files only, without leaking JSON metadata files.
- Offline **Notes** are treated as download-derived cache data rather than portable user state, so they are excluded from **Backup** exports and can be refreshed or fetched on demand for existing downloads.
