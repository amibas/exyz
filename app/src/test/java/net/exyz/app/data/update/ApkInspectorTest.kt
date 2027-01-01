package net.exyz.app.data

import net.exyz.app.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkInspectorTest {
    @get:Rule val temp = TemporaryFolder()

    private val installed = ApkIdentity(BuildConfig.APPLICATION_ID, "1.0.0", 42L, setOf("01"))
    private val update = installed.copy(versionName = "1.1.0", versionCode = 43L)

    private fun checkArchive(archive: ApkIdentity?, accepted: Boolean, current: ApkIdentity = installed) {
        val file = temp.newFile()
        val inspector = ApkInspector({ current }, { archive })
        assertEquals(archive.toString(), accepted, inspector.verify(file, "v1.1.0"))
        assertEquals("Inspection must not unlink a file in use", true, file.exists())
    }

    @Test
    fun keepsOnlyReadableArchivesForThisPackageReleaseAndHigherVersionCode() {
        checkArchive(update, true)
        checkArchive(update.copy(versionCode = 1L shl 32), true)
        checkArchive(null, false)
        checkArchive(update.copy(packageName = "net.other.app"), false)
        checkArchive(update, false, installed.copy(packageName = "net.other.app"))
        checkArchive(update.copy(versionName = "1.2.0"), false)
        checkArchive(update.copy(versionName = null), false)
        checkArchive(update.copy(versionCode = 42L), false)
        checkArchive(update.copy(versionCode = 41L), false)
    }

    @Test
    fun requiresCurrentSignerOrForwardRotationAndExactMultipleSignerSets() {
        val rotated = update.copy(signers = setOf("02"), history = setOf("01", "02"))
        checkArchive(rotated, true)
        checkArchive(update.copy(signers = setOf("02")), false)
        checkArchive(update.copy(signers = emptySet()), false)
        checkArchive(update, false, installed.copy(signers = emptySet()))
        val afterRotation = rotated.copy(versionCode = 42L)
        checkArchive(update, false, afterRotation)
        checkArchive(update.copy(signers = setOf("03"), history = setOf("01", "03")), false, afterRotation)
        val multiple = installed.copy(signers = setOf("01", "02"))
        checkArchive(update.copy(signers = setOf("02", "01")), true, multiple)
        checkArchive(update.copy(signers = setOf("01", "03")), false, multiple)
        checkArchive(update.copy(signers = multiple.signers), false)
        checkArchive(rotated, false, multiple)
    }
}
