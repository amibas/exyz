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

    fun installedPackage(): ApkIdentity? = try {
        installed()?.takeIf { it.packageName == BuildConfig.APPLICATION_ID }
    } catch (_: SecurityException) {
        null
    }

    /** Parsing has no side effects. Only the cache owner can safely unlink a rejected file. */
    fun verify(file: File, tagName: String): Boolean {
        val candidate = inspect(file) ?: return false
        val current = installedPackage() ?: return false
        return candidate.packageName == current.packageName &&
            candidate.versionName == tagName.removePrefix("v") &&
            candidate.versionCode > current.versionCode && candidate.canReplace(current)
    }

    fun isObsolete(file: File): Boolean {
        val current = installedPackage() ?: return false
        val candidate = inspect(file) ?: return false
        if (candidate.packageName != current.packageName) return false
        if (candidate.versionCode <= current.versionCode) return true
        val installedVersion = current.versionName?.let(ReleaseVersion::parse) ?: return false
        val candidateVersion = candidate.versionName?.let(ReleaseVersion::parse) ?: return false
        return candidateVersion <= installedVersion
    }

    private fun inspect(file: File): ApkIdentity? = try {
        archive(file)
    } catch (_: SecurityException) {
        null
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
