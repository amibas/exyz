package net.exyz.app.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import net.exyz.app.model.DownloadLocation
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Locale

internal val DownloadLocation.publicDirectory: String?
    get() = when (this) {
        DownloadLocation.PRIVATE -> null
        DownloadLocation.DOWNLOADS -> Environment.DIRECTORY_DOWNLOADS
        DownloadLocation.PICTURES -> Environment.DIRECTORY_PICTURES
        DownloadLocation.MOVIES -> Environment.DIRECTORY_MOVIES
    }

internal enum class PublicMediaCollection { DOWNLOADS, IMAGES, VIDEO }

internal fun publicMediaCollection(location: DownloadLocation, mime: String): PublicMediaCollection {
    val isImage = mime.startsWith("image/", ignoreCase = true)
    val isVideo = mime.startsWith("video/", ignoreCase = true)
    return when (location) {
        DownloadLocation.PICTURES -> if (isImage) PublicMediaCollection.IMAGES else PublicMediaCollection.DOWNLOADS
        DownloadLocation.MOVIES -> if (isVideo) PublicMediaCollection.VIDEO else PublicMediaCollection.DOWNLOADS
        DownloadLocation.DOWNLOADS, DownloadLocation.PRIVATE -> PublicMediaCollection.DOWNLOADS
    }
}

private const val NOMEDIA_FILE = ".nomedia"
internal const val LEGACY_PRIVATE_STAGING = "_staging"
private const val PUBLIC_PARTS_DIR = ".public_parts"

private fun publicPartKey(location: DownloadLocation, relativePath: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("${location.name}:$relativePath".toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }.take(32)
}

// Keep the actual destination beside the private part until Room acknowledges publication.
internal fun commitReceipt(part: File) = File(part.parentFile, "${part.name}.commit")

private fun recordDestination(part: File, uri: String) {
    commitReceipt(part).outputStream().use { output ->
        output.write("${part.length()}\n$uri".toByteArray())
        output.fd.sync()
    }
}

internal interface DownloadStorage {
    fun root(location: DownloadLocation): File

    fun resolve(location: DownloadLocation, relativePath: String): File =
        File(root(location), relativePath)

    /** Prepares the destination directories and the Private Storage marker. */
    fun prepareDestination(location: DownloadLocation, relativePath: String): File {
        val root = root(location)
        val target = File(root, relativePath)
        val parent = target.parentFile
        parent?.mkdirs()
        if (location == DownloadLocation.PRIVATE) {
            if (parent?.isDirectory != true) throw IOException("Cannot create download directory: $parent")
            val marker = File(root, NOMEDIA_FILE)
            if (!marker.isFile && !marker.createNewFile() && !marker.isFile) {
                throw IOException("Cannot create Private Storage marker: $marker")
            }
        }
        return target
    }

    /** Returns the per-Post `.part` file path without creating parent directories. */
    fun existingPartFileFor(location: DownloadLocation, relativePath: String): File {
        return if (location == DownloadLocation.PRIVATE) {
            val target = File(root(DownloadLocation.PRIVATE), relativePath)
            File(target.parentFile, ".${target.name}.part")
        } else {
            File(root(DownloadLocation.PRIVATE), "$PUBLIC_PARTS_DIR/${publicPartKey(location, relativePath)}.part")
        }
    }

    /** Returns the per-Post `.part` file path, preparing Private parent dirs and `.nomedia`. */
    fun partFileFor(location: DownloadLocation, relativePath: String): File {
        return if (location == DownloadLocation.PRIVATE) {
            val target = prepareDestination(DownloadLocation.PRIVATE, relativePath)
            File(target.parentFile, ".${target.name}.part")
        } else {
            val partRelative = "$PUBLIC_PARTS_DIR/${publicPartKey(location, relativePath)}.part"
            prepareDestination(DownloadLocation.PRIVATE, partRelative)
        }
    }

    /** Atomically renames a validated Private Storage `.part` file to its final path. */
    fun commitPrivatePart(partFile: File, relativePath: String): String {
        val target = prepareDestination(DownloadLocation.PRIVATE, relativePath)
        recordDestination(partFile, uriForFile(target))
        if (!relocate(partFile, target) || !isReadableFile(target)) {
            throw IOException("Cannot commit private download: $target")
        }
        partMetaFile(partFile).delete()
        return uriForFile(target)
    }

    /** Commits a validated app-private `.part` file into Public Storage and removes temp files. */
    fun commitPublicPart(
        partFile: File,
        location: DownloadLocation,
        relativePath: String,
        filename: String,
        mime: String,
    ): String

    /** One-time cleanup for pre-upgrade Private Storage `_staging` leftovers. */
    fun cleanupLegacyStaging() {
        val staging = try {
            File(root(DownloadLocation.PRIVATE), LEGACY_PRIVATE_STAGING)
        } catch (_: IOException) {
            return
        }
        if (staging.exists()) {
            staging.deleteRecursively()
        }
    }

    fun isReadable(uri: String?): Boolean

    fun localSize(uri: String): Long?

    fun openInputStream(uri: String): InputStream?

    fun writePublicDownload(directory: String, filename: String, mime: String, source: InputStream, beforePublish: () -> Unit)

    fun hasValidMediaHeader(uri: String): Boolean

    fun deleteUri(uri: String?)

    fun recoverCommit(part: File): String? {
        val receipt = commitReceipt(part)
        if (!receipt.isFile) return null
        val lines = receipt.readLines()
        val size = lines.firstOrNull()?.toLongOrNull() ?: return null
        val uri = lines.getOrNull(1) ?: return null
        if (fileFromUri(uri) != null && part.exists()) return null
        return uri.takeIf { localSize(it) == size && hasValidMediaHeader(it) }
    }

    fun fileFromUri(uri: String?): File?

    fun uriForFile(file: File): String

    fun deleteEmptyDirectory(directory: File): Boolean

    fun moveFile(source: File, target: File): Boolean

    fun copyVerifyDelete(source: File, target: File): Boolean

    fun relocate(source: File, target: File): Boolean {
        if (!isReadableFile(source)) return false
        if (sameFile(source, target)) return true
        if (moveFile(source, target)) return isReadableFile(target)
        return copyVerifyDelete(source, target)
    }

    fun isReadableFile(file: File): Boolean = try {
        file.inputStream().use { true }
    } catch (_: Exception) {
        false
    }

    fun sameFile(first: File, second: File): Boolean = try {
        first.canonicalFile == second.canonicalFile
    } catch (_: Exception) {
        first.absoluteFile == second.absoluteFile
    }
}

internal open class LocalDownloadStorage(
    private val roots: Map<DownloadLocation, File>,
) : DownloadStorage {
    constructor(root: File) : this(DownloadLocation.entries.associateWith { root })

    override fun root(location: DownloadLocation): File =
        roots[location] ?: error("No storage root configured for $location")

    override fun isReadable(uri: String?): Boolean {
        val file = fileFromUri(uri) ?: return false
        return isReadableFile(file)
    }

    override fun localSize(uri: String): Long? = fileFromUri(uri)?.takeIf { it.isFile }?.length()

    override fun openInputStream(uri: String): InputStream? = fileFromUri(uri)?.inputStream()

    override fun commitPublicPart(
        partFile: File,
        location: DownloadLocation,
        relativePath: String,
        filename: String,
        mime: String,
    ): String {
        val target = prepareDestination(location, relativePath)
        var index = 0
        while (true) {
            val file = numberedFile(target, index++)
            if (file.exists()) continue
            recordDestination(partFile, uriForFile(file))
            try {
                Files.move(partFile.toPath(), file.toPath())
            } catch (_: FileAlreadyExistsException) {
                continue
            }
            partMetaFile(partFile).delete()
            return uriForFile(file)
        }
    }

    override fun writePublicDownload(directory: String, filename: String, mime: String, source: InputStream, beforePublish: () -> Unit) {
        copyToPublicFile("$directory/$filename", source, beforePublish)
    }

    private fun numberedFile(target: File, index: Int): File {
        if (index == 0) return target
        val extension = target.extension.let { if (it.isEmpty()) "" else ".$it" }
        return File(target.parentFile, "${target.nameWithoutExtension} ($index)$extension")
    }

    protected fun copyToPublicFile(relativePath: String, source: InputStream, beforePublish: () -> Unit): File {
        val target = resolve(DownloadLocation.DOWNLOADS, relativePath)
        val directory = requireNotNull(target.parentFile)
        Files.createDirectories(directory.toPath())
        var index = 0
        while (true) {
            val file = numberedFile(target, index)
            val output = try {
                Files.newOutputStream(file.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            } catch (_: FileAlreadyExistsException) {
                index++
                continue
            }
            var complete = false
            try {
                output.use { source.copyTo(it) }
                beforePublish()
                complete = true
                return file
            } finally {
                if (!complete) file.delete()
            }
        }
    }

    override fun hasValidMediaHeader(uri: String): Boolean = try {
        openInputStream(uri)?.use(::hasValidMediaHeader) ?: false
    } catch (_: Exception) {
        false
    }

    override fun deleteUri(uri: String?) {
        fileFromUri(uri)?.delete()
    }

    override fun fileFromUri(uri: String?): File? {
        if (uri.isNullOrBlank()) return null
        return try {
            val parsed = URI(uri)
            if (!parsed.scheme.equals("file", ignoreCase = true)) return null
            File(parsed)
        } catch (_: Exception) {
            null
        }
    }

    override fun uriForFile(file: File): String = file.toURI().toString()

    override fun deleteEmptyDirectory(directory: File): Boolean {
        if (!directory.isDirectory) return false
        val entries = directory.listFiles()
        return entries != null && entries.isEmpty() && directory.delete()
    }

    override fun moveFile(source: File, target: File): Boolean {
        if (sameFile(source, target)) return true
        target.parentFile?.mkdirs()
        return try {
            source.renameTo(target)
        } catch (_: Exception) {
            false
        }
    }

    override fun copyVerifyDelete(source: File, target: File): Boolean {
        if (sameFile(source, target)) return true
        return try {
            target.parentFile?.mkdirs()
            source.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            val copied = target.isFile && target.length() == source.length() && isReadableFile(target)
            if (copied) {
                source.delete()
            } else {
                target.delete()
            }
            copied
        } catch (_: Exception) {
            target.delete()
            false
        }
    }

    protected fun hasValidMediaHeader(input: InputStream): Boolean {
        val header = ByteArray(16)
        var read = 0
        while (read < header.size) {
            val count = input.read(header, read, header.size - read)
            if (count <= 0) break
            read += count
        }
        fun byte(index: Int) = header[index].toInt() and 0xFF
        val jpeg = read >= 3 && byte(0) == 0xFF && byte(1) == 0xD8 && byte(2) == 0xFF
        val png = read >= 8 && byte(0) == 0x89 && byte(1) == 0x50 &&
            byte(2) == 0x4E && byte(3) == 0x47
        val gif = read >= 4 && byte(0) == 0x47 && byte(1) == 0x49 &&
            byte(2) == 0x46 && byte(3) == 0x38
        val webp = read >= 12 && byte(0) == 0x52 && byte(1) == 0x49 &&
            byte(2) == 0x46 && byte(3) == 0x46 &&
            byte(8) == 0x57 && byte(9) == 0x45 &&
            byte(10) == 0x42 && byte(11) == 0x50
        val isoBmff = read >= 8 && byte(4) == 0x66 && byte(5) == 0x74 &&
            byte(6) == 0x79 && byte(7) == 0x70
        val webm = read >= 4 && byte(0) == 0x1A && byte(1) == 0x45 &&
            byte(2) == 0xDF && byte(3) == 0xA3
        return jpeg || png || gif || webp || isoBmff || webm
    }
}

internal class AndroidDownloadStorage(
    context: Context,
) : LocalDownloadStorage(emptyMap()) {
    private val app = context.applicationContext

    @Suppress("DEPRECATION")
    override fun root(location: DownloadLocation): File {
        val publicDirectory = location.publicDirectory
        val directory = if (publicDirectory == null) {
            app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: throw IOException("Private Storage is unavailable")
        } else {
            Environment.getExternalStoragePublicDirectory(publicDirectory)
        }
        return File(directory, DownloadPaths.ROOT)
    }

    override fun isReadable(uri: String?): Boolean {
        if (uri.isNullOrBlank()) return false
        return try {
            val parsed = uri.toUri()
            when (parsed.scheme?.lowercase(Locale.ROOT)) {
                "file" -> parsed.path?.let { isReadableFile(File(it)) } == true
                else -> app.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { true } ?: false
            }
        } catch (_: Exception) {
            false
        }
    }

    override fun localSize(uri: String): Long? {
        return try {
            val parsed = uri.toUri()
            when (parsed.scheme?.lowercase(Locale.ROOT)) {
                "file" -> parsed.path?.let { File(it).length() }
                else -> app.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { descriptor ->
                    descriptor.length.takeIf { it >= 0L }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun openInputStream(uri: String): InputStream? {
        val parsed = uri.toUri()
        return if (parsed.scheme.equals("file", ignoreCase = true)) {
            parsed.path?.let { File(it).inputStream() }
        } else {
            app.contentResolver.openInputStream(parsed)
        }
    }

    override fun commitPublicPart(
        partFile: File,
        location: DownloadLocation,
        relativePath: String,
        filename: String,
        mime: String,
    ): String {
        val mimeType = mime.ifBlank { "application/octet-stream" }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val uri = super.commitPublicPart(partFile, location, relativePath, filename, mime)
            MediaScannerConnection.scanFile(app, arrayOf(requireNotNull(fileFromUri(uri)).absolutePath), arrayOf(mimeType), null)
            return uri
        }

        val publicDir = location.publicDirectory ?: throw IOException("Not a public location: $location")
        val parentDir = relativePath.substringBeforeLast('/', "").trim('/')
        val mediaRelativePath = if (parentDir.isEmpty()) {
            "$publicDir/${DownloadPaths.ROOT}/"
        } else {
            "$publicDir/${DownloadPaths.ROOT}/$parentDir/"
        }
        val collection = when (publicMediaCollection(location, mimeType)) {
            PublicMediaCollection.IMAGES -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            PublicMediaCollection.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            PublicMediaCollection.DOWNLOADS -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, mediaRelativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Cannot create public download")
        var published = false
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("Cannot write public download")
            output.use { dest ->
                partFile.inputStream().use { src -> src.copyTo(dest) }
            }
            recordDestination(partFile, uri.toString())
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            published = resolver.update(uri, values, null, null) == 1
            if (!published) throw IOException("Cannot publish public download")
            deletePartWithMeta(partFile)
            return uri.toString()
        } finally {
            if (!published) {
                try {
                    resolver.delete(uri, null, null)
                } catch (error: RuntimeException) {
                    Log.w("Downloads", "Could not remove incomplete public download", error)
                }
            }
        }
    }

    override fun recoverCommit(part: File): String? {
        val uri = super.recoverCommit(part) ?: return null
        if (part.exists() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (app.contentResolver.update(uri.toUri(), values, null, null) != 1) {
                throw IOException("Cannot publish recovered download")
            }
            deletePartWithMeta(part)
        }
        return uri
    }

    override fun writePublicDownload(directory: String, filename: String, mime: String, source: InputStream, beforePublish: () -> Unit) {
        val mimeType = mime.ifBlank { "application/octet-stream" }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val file = copyToPublicFile("$directory/$filename", source, beforePublish)
            MediaScannerConnection.scanFile(app, arrayOf(file.absolutePath), arrayOf(mimeType), null)
            return
        }

        val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, filename)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/${DownloadPaths.ROOT}/$directory/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(downloads, values) ?: throw IOException("Cannot create public download")
        var published = false
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("Cannot write public download")
            output.use { source.copyTo(it) }
            beforePublish()
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            published = resolver.update(uri, values, null, null) == 1
            if (!published) throw IOException("Cannot publish public download")
        } finally {
            if (!published) {
                try {
                    resolver.delete(uri, null, null)
                } catch (error: RuntimeException) {
                    Log.w("Downloads", "Could not remove incomplete export", error)
                }
            }
        }
    }

    override fun deleteUri(uri: String?) {
        if (uri.isNullOrBlank()) return
        val parsed = uri.toUri()
        try {
            when (parsed.scheme?.lowercase(Locale.ROOT)) {
                "file" -> parsed.path?.let { File(it).delete() }
                else -> app.contentResolver.delete(parsed, null, null)
            }
        } catch (_: Exception) {
            // The provider may already have removed the file.
        }
    }

    override fun fileFromUri(uri: String?): File? {
        if (uri.isNullOrBlank()) return null
        val parsed = uri.toUri()
        if (!parsed.scheme.equals("file", ignoreCase = true)) return null
        return parsed.path?.let(::File)
    }

    override fun uriForFile(file: File): String = Uri.fromFile(file).toString()
}
