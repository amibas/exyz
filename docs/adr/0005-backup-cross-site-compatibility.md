# Keep Backup Schema v1 with Additive Cross-Site Compatibility

Preserve `BACKUP_SCHEMA_VERSION = 1` and the encrypted envelope contract from `docs/adr/0002-passphrase-encrypted-backup-envelope.md` while relaxing **Backup** decoding and reconciliation across **Site** sets: older **Backups** that omit a newly added built-in **Site** preserve that **Site**'s local data in both `MERGE` and `REPLACE` modes, and newer **Backups** opened on older app builds skip unknown **Site** IDs with a restore-preview notice rather than failing with `MalformedBackup`. Because adding a built-in **Site** does not alter the v1 JSON structure or encryption envelope, treating omitted and unknown **Sites** additively prevents silent data loss on upgrade and avoids unnecessary cross-version breakage.

## Considered Options

- **Bump to `BACKUP_SCHEMA_VERSION = 2` for flexible **Site** maps**: Forces dual v1/v2 decode paths and prevents older builds from reading backups exported by newer builds even when the payload structure is unchanged.
- **Clear omitted built-in **Sites** in `REPLACE` mode**: Treats a **Site** that did not exist when an older **Backup** was created as an empty **Site**, silently wiping local bookmarks, subscriptions, settings, and guest preferences for newer **Sites** when restoring an older archive.
- **Reject any **Backup** containing unknown **Site** IDs**: Blocks restoring known **Site** data on slightly older app builds instead of surfacing a clear preview notice about skipped entries.

## Consequences

- **Omitted **Sites** preserve local state in every restore mode**: Consistent with Exyz's existing rule that omitted **Backup** categories preserve local data, any built-in **Site** absent from `sites` keeps its local library, saved searches, credentials, `siteContent`, and `guestPreferences` untouched in both `MERGE` and `REPLACE` modes, and is listed in `BackupPreviewSummary.omittedSites`.
- **Unknown **Sites** are skipped safely across all five **Site**-keyed locations**: Unknown `siteId` entries in `sites`, `accounts`, `settings.siteContent`, `settings.guestPreferences`, and `settings.activeSite` (making `activeSite` nullable to preserve the device's current **Site**) are skipped and reported via `skippedSiteIds`, while unencrypted **Backups** with any non-empty `accounts` object still fail with `PassphraseRequiredForAccounts` before skipping and **Backups** containing neither known **Sites** nor valid `settings` are rejected.
- **Exporters continue emitting all current built-in **Sites****: Only decoding, preview, and reconciliation accept partial or superset **Site** maps; future schema version bumps remain reserved for genuine envelope or structural breaks.
