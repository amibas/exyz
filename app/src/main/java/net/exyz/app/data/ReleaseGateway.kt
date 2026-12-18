package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.exyz.app.EXYZ_USER_AGENT
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal const val PROJECT_URL = "https://github.com/amibas/exyz"
private const val LATEST_RELEASE_URL = "https://api.github.com/repos/amibas/exyz/releases/latest"
private val VERSION_PATTERN = Regex("([0-9]+)\\.([0-9]+)\\.([0-9]+)")

@ConsistentCopyVisibility
internal data class ReleaseVersion private constructor(
    private val major: Int,
    private val minor: Int,
    private val patch: Int,
) : Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }

    companion object {
        fun parse(value: String): ReleaseVersion? {
            val match = VERSION_PATTERN.matchEntire(value.removePrefix("v")) ?: return null
            val (major, minor, patch) = match.destructured
            return ReleaseVersion(
                major.toIntOrNull() ?: return null,
                minor.toIntOrNull() ?: return null,
                patch.toIntOrNull() ?: return null,
            )
        }
    }
}

internal data class AppRelease(val tag: String, val version: ReleaseVersion) {
    val pageUrl: String get() = "$PROJECT_URL/releases/tag/$tag"
}

internal class ReleaseGateway {
    suspend fun latest(): AppRelease? = withContext(Dispatchers.IO) {
        val connection = URL(LATEST_RELEASE_URL).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", EXYZ_USER_AGENT)
            when (val status = connection.responseCode) {
                HttpsURLConnection.HTTP_OK -> connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val tag = JSONObject(reader.readText()).getString("tag_name")
                    val version = ReleaseVersion.parse(tag) ?: throw IOException("Unsupported release tag")
                    AppRelease(tag, version)
                }
                HttpsURLConnection.HTTP_NOT_FOUND -> null
                else -> throw IOException("GitHub returned HTTP $status")
            }
        } finally {
            connection.disconnect()
        }
    }
}
