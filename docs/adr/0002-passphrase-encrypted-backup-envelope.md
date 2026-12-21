# Passphrase-Encrypted Whole-Backup Envelope for Cross-Device Account Portability

When a user exports a **Backup** that includes signed-in **Site** accounts (username and API key), require a user-chosen passphrase and encrypt the entire backup payload with PBKDF2-HMAC-SHA256 and AES-256-GCM inside a versioned JSON envelope, while allowing unencrypted JSON (or optional passphrase encryption) when accounts are excluded. Because on-device credentials are protected by non-exportable `AndroidKeyStore` keys, cross-device transfer cannot reuse device keystore ciphertext and must instead re-encrypt under a portable user secret and re-seal into the target device's `AndroidKeyStore` on import.

## Considered Options

- **Encrypt only the credentials field and leave the rest of the backup plaintext**: Lets the importer display bookmark and subscription counts before prompting for a passphrase, but leaves sensitive user data (bookmarks, blacklists, saved searches, and **Browsing History**) exposed in plaintext alongside encrypted credentials.
- **Exclude accounts from Backup entirely**: Eliminates passphrase UX and credential handling, but forces users migrating across phones or tablets to manually re-enter API keys for every **Site**.
- **Separate account export file from the main Backup**: Keeps the main backup simpler, but forces multi-device users to manage two files and two restore flows.

## Consequences

- Importing an encrypted **Backup** prompts for the passphrase before displaying the restore summary; an incorrect passphrase fails authentication cleanly without mutating local data.
- The versioned envelope (KDF parameters, salt, IV, cipher, ciphertext) becomes a long-lived compatibility contract that future versions must continue to decrypt.
- **Backup** files remain portable across devices and reinstalls without weakening at-rest credential isolation, because imported credentials are immediately re-encrypted with the target device's `AndroidKeyStore`.
