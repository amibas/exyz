package net.exyz.app.data

import net.exyz.app.model.Site

/** The caller owns the passphrase array and clears it after use. */
internal fun encodeBackup(payload: BackupPayload, passphrase: CharArray? = null): String {
    requireSupportedVersion(payload.schemaVersion)
    val password = passphrase?.takeIf { it.isNotEmpty() }
    val accounts = payload.snapshot.accounts
    if (!accounts.isNullOrEmpty() && password == null) throw BackupException.PassphraseRequiredForAccounts()
    if (payload.snapshot.sites.keys != Site.entries.toSet()) malformedBackup()
    val sites = Site.entries.associate { site ->
        site.id to encodeSiteSnapshot(site, payload.snapshot.sites.getValue(site))
    }
    val body = BackupJsonObject(buildMap {
        put("sites", BackupJsonObject(sites))
        if (accounts != null) put("accounts", encodeAccounts(accounts))
        payload.snapshot.settings?.let { put("settings", it.toBackupJson()) }
    })
    val info = BackupFileInfo(payload.schemaVersion, payload.exportedAt, encrypted = password != null)
    val envelope = if (password == null) {
        backupObject(
            "schemaVersion" to info.schemaVersion,
            "exportedAt" to info.exportedAt,
            "encrypted" to false,
            "payload" to body,
        )
    } else {
        encryptBackup(info, body, password)
    }
    return writeBackupJson(envelope)
}

/** Reads envelope metadata without decrypting. Encrypted metadata is authenticated by decodeBackup. */
internal fun inspectBackup(rawJson: String): BackupFileInfo = readBackupJson(rawJson).fileInfo()

/** The caller owns the passphrase array and clears it after use. */
internal fun decodeBackup(rawJson: String, passphrase: CharArray? = null): BackupPayload {
    val file = readBackupJson(rawJson)
    val info = file.fileInfo()
    val body = if (info.encrypted) {
        if (passphrase == null || passphrase.isEmpty()) throw BackupException.PassphraseRequired()
        decryptBackup(info, file, passphrase)
    } else {
        file.objectField("payload")
    }
    val accounts = body.optionalObject("accounts")
    if (!info.encrypted && accounts != null && accounts.entries.isNotEmpty()) {
        throw BackupException.PassphraseRequiredForAccounts()
    }
    val sites = body.objectField("sites")
    if (sites.entries.keys != Site.entries.mapTo(HashSet()) { it.id }) malformedBackup()
    val snapshot = BackupSnapshot(
        sites = Site.entries.associateWith { site ->
            decodeSiteSnapshot(site, sites.objectField(site.id))
        },
        accounts = accounts?.let(::decodeAccounts),
        settings = body.optionalObject("settings")?.toBackupSettings(),
    )
    return BackupPayload(info.exportedAt, snapshot, info.schemaVersion, info.encrypted)
}

private fun encodeAccounts(accounts: Map<Site, BackupAccount>) = BackupJsonObject(accounts.mapKeys { it.key.id }
    .mapValues { (id, account) ->
        if (account.site.id != id || account.username.isEmpty() || account.key.isEmpty()) malformedBackup()
        backupObject("username" to account.username, "key" to account.key, "accountId" to account.accountId)
    })

private fun decodeAccounts(accounts: BackupJsonObject): Map<Site, BackupAccount> = buildMap {
    for ((id, value) in accounts.entries) {
        val site = Site.fromId(id) ?: malformedBackup()
        val account = value.asBackupObject()
        val username = account.string("username")
        val key = account.string("key")
        if (username.isEmpty() || key.isEmpty()) malformedBackup()
        val accountId = account.nullableString("accountId")?.takeIf { it.isNotBlank() }
        put(site, BackupAccount(site, username, key, accountId))
    }
}

private fun BackupJsonObject.fileInfo(): BackupFileInfo {
    val version = int("schemaVersion")
    requireSupportedVersion(version)
    val info = BackupFileInfo(version, long("exportedAt"), boolean("encrypted"))
    val valid = if (info.encrypted) {
        fieldsAre("schemaVersion", "exportedAt", "encrypted", "kdf", "iterations", "salt", "cipher", "iv", "ciphertext")
    } else {
        fieldsAre("schemaVersion", "exportedAt", "encrypted", "payload") && field("payload") is BackupJsonObject
    }
    if (!valid) malformedBackup()
    return info
}

private fun requireSupportedVersion(version: Int) {
    if (version != BACKUP_SCHEMA_VERSION) throw BackupException.UnsupportedSchemaVersion(version)
}
