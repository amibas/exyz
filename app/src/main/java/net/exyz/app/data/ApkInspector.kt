package net.exyz.app.data

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import net.exyz.app.BuildConfig
import java.io.File

internal data class ApkIdentity(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val signers: Set<String>,
    val history: Set<String> = emptySet(),
) {
    fun canReplace(current: ApkIdentity): Boolean {
        if (signers.isEmpty() || current.signers.isEmpty()) return false
        if (signers == current.signers) return true
        // Only a candidate's proof of rotation can authorize a new single signer.
        return signers.size == 1 && current.signers.size == 1 && current.signers.single() in history
    }
}

internal class ApkInspector(
    private val installed: () -> ApkIdentity?,
    private val archive: (File) -> ApkIdentity?,
) {
    @Suppress("DEPRECATION")
    constructor(pm: PackageManager) : this(
        installed = {
            try {
                pm.getPackageInfo(BuildConfig.APPLICATION_ID, signingFlags()).identity()
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        },
        archive = { pm.getPackageArchiveInfo(it.absolutePath, signingFlags())?.identity() },
    )

    /** The caller runs archive parsing off the main thread. */
    fun verify(file: File, tagName: String? = null): Boolean {
        var accepted = false
        try {
            val candidate = archive(file) ?: return false
            val current = installed() ?: return false
            val versionMatches = tagName == null || candidate.versionName == tagName.removePrefix("v")
            accepted = candidate.packageName == BuildConfig.APPLICATION_ID &&
                versionMatches &&
                candidate.versionCode > current.versionCode && candidate.canReplace(current)
            return accepted
        } catch (_: SecurityException) {
            return false
        } finally {
            if (!accepted) file.delete()
        }
    }
}

@Suppress("DEPRECATION")
private fun signingFlags() = if (Build.VERSION.SDK_INT >= 28) {
    PackageManager.GET_SIGNING_CERTIFICATES
} else {
    PackageManager.GET_SIGNATURES
}

private fun Array<Signature>.certificates() = mapTo(mutableSetOf()) { it.toCharsString() }

@Suppress("DEPRECATION")
private fun PackageInfo.identity(): ApkIdentity? {
    if (Build.VERSION.SDK_INT < 28) {
        return ApkIdentity(packageName, versionName, versionCode.toLong(), signatures?.certificates() ?: return null)
    }
    val signing = signingInfo ?: return null
    val signers = signing.apkContentsSigners?.certificates() ?: return null
    val history = if (signing.hasMultipleSigners()) {
        if (signers.size < 2) return null
        emptySet()
    } else {
        val lineage = signing.signingCertificateHistory ?: return null
        if (signers.size != 1 || lineage.lastOrNull()?.toCharsString() != signers.single()) return null
        lineage.certificates()
    }
    return ApkIdentity(packageName, versionName, longVersionCode, signers, history)
}
