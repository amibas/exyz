package net.exyz.app.data

import net.exyz.app.model.DownloadLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadStorageTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var roots: Map<DownloadLocation, File>
    private lateinit var storage: LocalDownloadStorage

    @Before
    fun setUp() {
        roots = DownloadLocation.entries.associateWith { location ->
            File(temp.newFolder(location.name), "Exyz")
        }
        storage = LocalDownloadStorage(roots)
    }

    @Test
    fun privateDestinationResolvesUnderPrivateRootAndCreatesNoMediaMarker() {
        val target = storage.prepareDestination(
            DownloadLocation.PRIVATE,
            "singles/e621_119_artist.jpg",
        )
        val privateRoot = roots.getValue(DownloadLocation.PRIVATE)

        assertEquals(File(privateRoot, "singles/e621_119_artist.jpg"), target)
        assertTrue(target.parentFile?.isDirectory == true)
        assertTrue(File(privateRoot, ".nomedia").isFile)
        assertFalse(File(roots.getValue(DownloadLocation.DOWNLOADS), ".nomedia").exists())

        assertTrue(File(privateRoot, ".nomedia").delete())
        storage.prepareDestination(DownloadLocation.PRIVATE, "pools/e621_48_Forest_Walk/001_e621_119_artist.jpg")
        assertTrue(File(privateRoot, ".nomedia").isFile)
        assertTrue(File(privateRoot, "pools/e621_48_Forest_Walk").isDirectory)
    }

    @Test
    fun successfulMovePreservesTargetEvenWhenReadabilityCheckFails() {
        val source = temp.newFile("source.jpg").apply { writeText("image bytes") }
        val target = File(temp.root, "target.jpg")
        val storage = object : LocalDownloadStorage(roots) {
            override fun isReadableFile(file: File): Boolean = file != target && super.isReadableFile(file)
        }

        assertFalse(storage.relocate(source, target))
        assertFalse(source.exists())
        assertEquals("image bytes", target.readText())
    }

    @Test
    fun publicDestinationDoesNotCreateNoMediaMarker() {
        val target = storage.prepareDestination(
            DownloadLocation.DOWNLOADS,
            "singles/e621_119_artist.jpg",
        )

        assertEquals(File(roots.getValue(DownloadLocation.DOWNLOADS), "singles/e621_119_artist.jpg"), target)
        assertTrue(target.parentFile?.isDirectory == true)
        assertFalse(File(roots.getValue(DownloadLocation.DOWNLOADS), ".nomedia").exists())
    }
}
