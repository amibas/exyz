package net.exyz.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import net.exyz.app.EXYZ_USER_AGENT
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

internal const val PROJECT_URL = "https://github.com/amibas/exyz"
internal const val LATEST_RELEASE_URL = "https://api.github.com/repos/amibas/exyz/releases/latest"
internal const val STARTUP_UPDATE_COOLDOWN_MILLIS = 24L * 60L * 60L * 1000L
internal const val MIN_RATE_LIMIT_BACKOFF_MILLIS = 60L * 1000L

private const val GITHUB_ACCEPT_HEADER = "application/vnd.github+json"
private const val MAX_RELEASE_JSON_BYTES = 1_048_576L
private const val MAX_SIDECAR_BYTES = 4_096L

private val VERSION_PATTERN = Regex("([0-9]+)\\.([0-9]+)\\.([0-9]+)")
private val STRICT_TAG_PATTERN = Regex("v([0-9]+)\\.([0-9]+)\\.([0-9]+)")
private val NATIVE_DIGEST_PATTERN = Regex("sha256:([0-9a-fA-F]{64})")
private val HEX_SHA256_PATTERN = Regex("[0-9a-fA-F]{64}")

private val releaseJsonCodec = Json {
    ignoreUnknownKeys = true
    isLenient = false
}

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
        fun parse(value: String): ReleaseVersion? = parseMatch(VERSION_PATTERN.matchEntire(value.removePrefix("v")))

        fun parseStrictTag(value: String): ReleaseVersion? = parseMatch(STRICT_TAG_PATTERN.matchEntire(value))

        private fun parseMatch(match: MatchResult?): ReleaseVersion? {
            if (match == null) return null
            val (major, minor, patch) = match.destructured
            return ReleaseVersion(
                major.toIntOrNull() ?: return null,
                minor.toIntOrNull() ?: return null,
                patch.toIntOrNull() ?: return null,
            )
        }
    }
}

@Serializable
internal enum class ReleaseDigestSource {
    NATIVE_DIGEST,
    SIDECAR,
}

@Serializable
internal data class ReleaseApkAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val contentType: String? = null,
    val sha256: String,
    val digestSource: ReleaseDigestSource,
)

internal data class AppRelease(
    val tag: String,
    val version: ReleaseVersion,
    val name: String? = null,
    val body: String? = null,
    val publishedAt: String? = null,
    val htmlUrl: String = "$PROJECT_URL/releases/tag/$tag",
    val asset: ReleaseApkAsset,
) {
    val pageUrl: String get() = htmlUrl.ifBlank { "$PROJECT_URL/releases/tag/$tag" }
}

internal sealed interface ReleaseFailure {
    val safeMessage: String

    data class Network(override val safeMessage: String) : ReleaseFailure

    data class RateLimited(val retryAtMillis: Long) : ReleaseFailure {
        override val safeMessage: String get() = "GitHub API rate limit exceeded"
    }

    data class InvalidRelease(override val safeMessage: String) : ReleaseFailure
}

internal sealed interface ReleaseCheckResult {
    data class Fetched(
        val release: AppRelease,
        val etag: String?,
        val cachedReleaseJson: String,
    ) : ReleaseCheckResult

    data class NotModified(
        val release: AppRelease,
        val etag: String?,
        val cachedReleaseJson: String,
    ) : ReleaseCheckResult

    data object NoRelease : ReleaseCheckResult

    data class Failed(val failure: ReleaseFailure) : ReleaseCheckResult
}

internal sealed interface DigestResolution {
    data class Resolved(val sha256: String, val source: ReleaseDigestSource) : DigestResolution
    data class Invalid(val reason: String) : DigestResolution
}

@Serializable
private data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String,
    val name: String? = null,
    val body: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GitHubAssetDto> = emptyList(),
)

@Serializable
private data class GitHubAssetDto(
    val name: String,
    @SerialName("browser_download_url") val browserDownloadUrl: String,
    val size: Long,
    @SerialName("content_type") val contentType: String? = null,
    val digest: String? = null,
    val state: String? = null,
)

@Serializable
private data class CachedReleaseSnapshot(
    val tag: String,
    val name: String? = null,
    val body: String? = null,
    val publishedAt: String? = null,
    val htmlUrl: String,
    val asset: ReleaseApkAsset,
)

internal fun isStartupCooldownActive(
    lastCheckAtMillis: Long?,
    nowMillis: Long,
    cooldownMillis: Long = STARTUP_UPDATE_COOLDOWN_MILLIS,
): Boolean {
    if (lastCheckAtMillis == null || nowMillis < lastCheckAtMillis) return false
    return (nowMillis - lastCheckAtMillis) < cooldownMillis
}

internal fun isRateLimitBackoffActive(
    resetAtMillis: Long?,
    nowMillis: Long,
): Boolean = resetAtMillis != null && nowMillis < resetAtMillis

internal fun parseRateLimitResetAtMillis(
    retryAfterHeader: String?,
    rateLimitResetHeader: String?,
    nowMillis: Long,
): Long {
    val retryAfterDeadline = retryAfterHeader?.trim()?.toLongOrNull()
        ?.takeIf { it >= 0L }
        ?.let { seconds ->
            val delta = if (seconds > Long.MAX_VALUE / 1000L) Long.MAX_VALUE else seconds * 1000L
            if (Long.MAX_VALUE - nowMillis < delta) Long.MAX_VALUE else nowMillis + delta
        }
    val resetDeadline = rateLimitResetHeader?.trim()?.toLongOrNull()
        ?.takeIf { it > 0L }
        ?.let { epochSeconds ->
            if (epochSeconds > Long.MAX_VALUE / 1000L) Long.MAX_VALUE else epochSeconds * 1000L
        }
    val serverDeadline = listOfNotNull(retryAfterDeadline, resetDeadline).maxOrNull()
    val fallbackDeadline = if (Long.MAX_VALUE - nowMillis < MIN_RATE_LIMIT_BACKOFF_MILLIS) {
        Long.MAX_VALUE
    } else {
        nowMillis + MIN_RATE_LIMIT_BACKOFF_MILLIS
    }
    return if (serverDeadline != null && serverDeadline > nowMillis) serverDeadline else fallbackDeadline
}

internal fun parseExpectedSha256(
    nativeDigest: String?,
    sidecarContent: String?,
    expectedApkName: String,
): DigestResolution {
    val parsedNative = if (nativeDigest != null) {
        val match = NATIVE_DIGEST_PATTERN.matchEntire(nativeDigest)
            ?: return DigestResolution.Invalid("Malformed APK SHA-256 digest")
        match.groupValues[1].lowercase(Locale.ROOT)
    } else {
        null
    }

    val parsedSidecar = if (sidecarContent != null) {
        parseSidecarSha256(sidecarContent, expectedApkName)
            ?: return DigestResolution.Invalid("Malformed SHA-256 sidecar")
    } else {
        null
    }

    return when {
        parsedNative != null && parsedSidecar != null -> {
            if (parsedNative != parsedSidecar) {
                DigestResolution.Invalid("Conflicting SHA-256 hash evidence")
            } else {
                DigestResolution.Resolved(parsedNative, ReleaseDigestSource.NATIVE_DIGEST)
            }
        }
        parsedNative != null -> DigestResolution.Resolved(parsedNative, ReleaseDigestSource.NATIVE_DIGEST)
        parsedSidecar != null -> DigestResolution.Resolved(parsedSidecar, ReleaseDigestSource.SIDECAR)
        else -> DigestResolution.Invalid("Missing APK SHA-256 hash")
    }
}

private fun parseSidecarSha256(raw: String, expectedApkName: String): String? {
    val stripped = when {
        raw.endsWith("\r\n") -> raw.dropLast(2)
        raw.endsWith("\n") -> raw.dropLast(1)
        else -> raw
    }
    val pattern = Regex("^([0-9a-fA-F]{64})  ${Regex.escape(expectedApkName)}$")
    val match = pattern.matchEntire(stripped) ?: return null
    return match.groupValues[1].lowercase(Locale.ROOT)
}

internal fun decodeCachedRelease(
    rawJson: String?,
    allowCleartextForTesting: Boolean = false,
): AppRelease? {
    if (rawJson.isNullOrBlank()) return null
    val snapshot = try {
        releaseJsonCodec.decodeFromString<CachedReleaseSnapshot>(rawJson)
    } catch (_: SerializationException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    val version = ReleaseVersion.parseStrictTag(snapshot.tag) ?: return null
    val expectedApkName = "Exyz-${snapshot.tag}.apk"
    if (snapshot.asset.name != expectedApkName) return null
    if (snapshot.asset.sizeBytes <= 0L) return null
    if (!isAllowedReleaseUrl(snapshot.asset.downloadUrl, allowCleartextForTesting)) return null
    if (!HEX_SHA256_PATTERN.matches(snapshot.asset.sha256)) return null
    val safeHtmlUrl = if (isAllowedReleaseUrl(snapshot.htmlUrl, allowCleartextForTesting = false)) {
        snapshot.htmlUrl
    } else {
        "$PROJECT_URL/releases/tag/${snapshot.tag}"
    }
    return AppRelease(
        tag = snapshot.tag,
        version = version,
        name = snapshot.name,
        body = snapshot.body,
        publishedAt = snapshot.publishedAt,
        htmlUrl = safeHtmlUrl,
        asset = snapshot.asset.copy(sha256 = snapshot.asset.sha256.lowercase(Locale.ROOT)),
    )
}

private fun encodeCachedRelease(release: AppRelease): String =
    releaseJsonCodec.encodeToString(
        CachedReleaseSnapshot(
            tag = release.tag,
            name = release.name,
            body = release.body,
            publishedAt = release.publishedAt,
            htmlUrl = release.htmlUrl,
            asset = release.asset,
        ),
    )

private fun isAllowedReleaseUrl(url: String, allowCleartextForTesting: Boolean): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    return when {
        parsed.scheme == "https" -> true
        allowCleartextForTesting && parsed.scheme == "http" &&
            (parsed.host == "127.0.0.1" || parsed.host == "localhost") -> true
        else -> false
    }
}

private fun defaultReleaseHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .followSslRedirects(false)
    .build()

internal class ReleaseGateway(
    httpClient: OkHttpClient = defaultReleaseHttpClient(),
    private val latestReleaseUrl: String = LATEST_RELEASE_URL,
    private val clock: () -> Long = System::currentTimeMillis,
    private val allowCleartextForTesting: Boolean = false,
) {
    private val client: OkHttpClient = httpClient.newBuilder()
        .followSslRedirects(false)
        .build()

    suspend fun latest(): AppRelease? = when (val result = fetchLatest()) {
        is ReleaseCheckResult.Fetched -> result.release
        is ReleaseCheckResult.NotModified -> result.release
        ReleaseCheckResult.NoRelease -> null
        is ReleaseCheckResult.Failed -> throw IOException(result.failure.safeMessage)
    }

    suspend fun fetchLatest(
        cachedEtag: String? = null,
        cachedReleaseJson: String? = null,
    ): ReleaseCheckResult = withContext(Dispatchers.IO) {
        val canRevalidate = !cachedEtag.isNullOrBlank() && !cachedReleaseJson.isNullOrBlank()
        val requestBuilder = Request.Builder()
            .url(latestReleaseUrl)
            .header("Accept", GITHUB_ACCEPT_HEADER)
            .header("User-Agent", EXYZ_USER_AGENT)
            .removeHeader("Authorization")
            .removeHeader("Cookie")
        if (canRevalidate) {
            requestBuilder.header("If-None-Match", cachedEtag)
        }

        val response = try {
            client.newCall(requestBuilder.build()).execute()
        } catch (error: IOException) {
            return@withContext ReleaseCheckResult.Failed(
                ReleaseFailure.Network("Network request failed (${error.javaClass.simpleName})"),
            )
        }

        response.use { res ->
            when (res.code) {
                200 -> {
                    val bodyText = readBoundedUtf8(res, MAX_RELEASE_JSON_BYTES)
                        ?: return@withContext ReleaseCheckResult.Failed(
                            ReleaseFailure.InvalidRelease("Release metadata response too large or empty"),
                        )
                    val etag = res.header("ETag")
                    parseReleaseResponse(bodyText, etag)
                }
                304 -> {
                    val cached = decodeCachedRelease(cachedReleaseJson, allowCleartextForTesting)
                        ?: return@withContext ReleaseCheckResult.Failed(
                            ReleaseFailure.InvalidRelease("Cached release snapshot is missing or invalid"),
                        )
                    ReleaseCheckResult.NotModified(
                        release = cached,
                        etag = res.header("ETag") ?: cachedEtag,
                        cachedReleaseJson = cachedReleaseJson!!,
                    )
                }
                404 -> ReleaseCheckResult.NoRelease
                403, 429 -> handleRateLimitOrHttpFailure(res)
                in 300..399 -> ReleaseCheckResult.Failed(
                    ReleaseFailure.Network("Unexpected redirect (HTTP ${res.code})"),
                )
                else -> ReleaseCheckResult.Failed(
                    ReleaseFailure.Network("GitHub returned HTTP ${res.code}"),
                )
            }
        }
    }

    private fun handleRateLimitOrHttpFailure(response: okhttp3.Response): ReleaseCheckResult.Failed {
        val status = response.code
        val remaining = response.header("X-RateLimit-Remaining")?.trim()?.toIntOrNull()
        val retryAfter = response.header("Retry-After")
        val resetHeader = response.header("X-RateLimit-Reset")
        val bodySnippet = if (status == 403 && remaining != 0 && retryAfter == null) {
            readBoundedUtf8(response, MAX_SIDECAR_BYTES).orEmpty()
        } else {
            ""
        }
        val isRateLimited = status == 429 ||
            remaining == 0 ||
            retryAfter != null ||
            bodySnippet.contains("rate limit", ignoreCase = true)

        return if (isRateLimited) {
            val retryAt = parseRateLimitResetAtMillis(
                retryAfterHeader = retryAfter,
                rateLimitResetHeader = resetHeader,
                nowMillis = clock(),
            )
            ReleaseCheckResult.Failed(ReleaseFailure.RateLimited(retryAt))
        } else {
            ReleaseCheckResult.Failed(ReleaseFailure.Network("GitHub returned HTTP $status"))
        }
    }

    private fun parseReleaseResponse(bodyText: String, etag: String?): ReleaseCheckResult {
        val dto = try {
            releaseJsonCodec.decodeFromString<GitHubReleaseDto>(bodyText)
        } catch (_: SerializationException) {
            return ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Malformed release JSON"))
        } catch (_: IllegalArgumentException) {
            return ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Malformed release JSON"))
        }

        if (dto.draft || dto.prerelease) {
            return ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Release is not a stable release"))
        }
        val version = ReleaseVersion.parseStrictTag(dto.tagName)
            ?: return ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Unsupported release tag"))

        val expectedApkName = "Exyz-${dto.tagName}.apk"
        val apkMatches = dto.assets.filter { it.name == expectedApkName && it.state == "uploaded" }
        if (apkMatches.size != 1) {
            return ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Expected exactly one uploaded APK asset"))
        }
        val apk = apkMatches.single()
        if (apk.size <= 0L) {
            return ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("APK asset size must be positive"))
        }
        if (!isAllowedReleaseUrl(apk.browserDownloadUrl, allowCleartextForTesting)) {
            return ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("APK asset URL must use HTTPS"))
        }

        val digestResolution = if (apk.digest != null) {
            parseExpectedSha256(nativeDigest = apk.digest, sidecarContent = null, expectedApkName = expectedApkName)
        } else {
            val expectedSidecarName = "$expectedApkName.sha256"
            val sidecarMatches = dto.assets.filter { it.name == expectedSidecarName && it.state == "uploaded" }
            if (sidecarMatches.size != 1) {
                return ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Missing or ambiguous SHA-256 sidecar"))
            }
            val sidecar = sidecarMatches.single()
            if (sidecar.size <= 0L || sidecar.size > MAX_SIDECAR_BYTES) {
                return ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Invalid SHA-256 sidecar size"))
            }
            if (!isAllowedReleaseUrl(sidecar.browserDownloadUrl, allowCleartextForTesting)) {
                return ReleaseCheckResult.Failed(ReleaseFailure.InvalidRelease("Sidecar URL must use HTTPS"))
            }
            when (val fetched = fetchSidecar(sidecar.browserDownloadUrl)) {
                is SidecarFetch.Content -> parseExpectedSha256(
                    nativeDigest = null,
                    sidecarContent = fetched.text,
                    expectedApkName = expectedApkName,
                )
                is SidecarFetch.Failure -> return ReleaseCheckResult.Failed(fetched.failure)
            }
        }

        val resolvedDigest = when (digestResolution) {
            is DigestResolution.Resolved -> digestResolution
            is DigestResolution.Invalid -> return ReleaseCheckResult.Failed(
                ReleaseFailure.InvalidRelease(digestResolution.reason),
            )
        }

        val safeHtmlUrl = dto.htmlUrl
            ?.takeIf { isAllowedReleaseUrl(it, allowCleartextForTesting = false) }
            ?: "$PROJECT_URL/releases/tag/${dto.tagName}"
        val release = AppRelease(
            tag = dto.tagName,
            version = version,
            name = dto.name,
            body = dto.body,
            publishedAt = dto.publishedAt,
            htmlUrl = safeHtmlUrl,
            asset = ReleaseApkAsset(
                name = apk.name,
                downloadUrl = apk.browserDownloadUrl,
                sizeBytes = apk.size,
                contentType = apk.contentType,
                sha256 = resolvedDigest.sha256,
                digestSource = resolvedDigest.source,
            ),
        )
        return ReleaseCheckResult.Fetched(
            release = release,
            etag = etag,
            cachedReleaseJson = encodeCachedRelease(release),
        )
    }

    private sealed interface SidecarFetch {
        data class Content(val text: String) : SidecarFetch
        data class Failure(val failure: ReleaseFailure) : SidecarFetch
    }

    private fun fetchSidecar(url: String): SidecarFetch {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", EXYZ_USER_AGENT)
            .removeHeader("Authorization")
            .removeHeader("Cookie")
            .build()
        val response = try {
            client.newCall(request).execute()
        } catch (error: IOException) {
            return SidecarFetch.Failure(
                ReleaseFailure.Network("Sidecar download failed (${error.javaClass.simpleName})"),
            )
        }
        return response.use { res ->
            when (res.code) {
                200 -> {
                    val text = readBoundedUtf8(res, MAX_SIDECAR_BYTES)
                        ?: return@use SidecarFetch.Failure(
                            ReleaseFailure.InvalidRelease("SHA-256 sidecar response too large or empty"),
                        )
                    SidecarFetch.Content(text)
                }
                403, 429 -> SidecarFetch.Failure(handleRateLimitOrHttpFailure(res).failure)
                in 300..399 -> SidecarFetch.Failure(
                    ReleaseFailure.Network("Unexpected sidecar redirect (HTTP ${res.code})"),
                )
                else -> SidecarFetch.Failure(
                    ReleaseFailure.InvalidRelease("SHA-256 sidecar returned HTTP ${res.code}"),
                )
            }
        }
    }

    private fun readBoundedUtf8(response: okhttp3.Response, maxBytes: Long): String? {
        val body = response.body ?: return null
        val source = body.source()
        source.request(maxBytes + 1L)
        if (source.buffer.size > maxBytes) return null
        val text = source.buffer.readUtf8()
        return text.ifEmpty { null }
    }
}
