package com.dchernykh.chronometer.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class BackupWriterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val writer = BackupWriter()

    @Test
    fun writesResultsFileWithEveryItem() {
        val folder = temp.newFolder("data")
        val ok = writer.writeSnapshot(folder.path, listOf("1#t#nextLap#", "2#t#DSQ#"), 111)
        assertTrue(ok)
        assertEquals("1#t#nextLap#\n2#t#DSQ#\n", File(folder, "results.txt").readText())
    }

    @Test
    fun writesBackupSnapshotPerPress() {
        val folder = temp.newFolder("data")
        writer.writeSnapshot(folder.path, listOf("1#t#nextLap#"), 222)
        assertEquals("1#t#nextLap#\n", File(folder, "backup/222.txt").readText())
    }

    @Test
    fun leavesNoTempFileBehind() {
        val folder = temp.newFolder("data")
        writer.writeSnapshot(folder.path, listOf("x"), 1)
        assertFalse(File(folder, "results.txt.tmp").exists())
    }

    @Test
    fun emptyListWritesEmptyFile() {
        val folder = temp.newFolder("data")
        assertTrue(writer.writeSnapshot(folder.path, emptyList(), 1))
        assertEquals("", File(folder, "results.txt").readText())
    }

    @Test
    fun inaccessibleFolderReturnsFalse() {
        // The parent is a regular file, so the folder cannot be created.
        val notADir = temp.newFile("blocker")
        val ok = writer.writeSnapshot(File(notADir, "sub").path, listOf("x"), 1)
        assertFalse(ok)
    }

    @Test
    fun overwritingReplacesContentAtomically() {
        val folder = temp.newFolder("data")
        writer.writeSnapshot(folder.path, listOf("first#t#nextLap#"), 1)
        writer.writeSnapshot(folder.path, listOf("second#t#DSQ#"), 2)
        assertEquals("second#t#DSQ#\n", File(folder, "results.txt").readText())
        assertFalse(File(folder, "results.txt.tmp").exists())
    }

    @Test
    fun failedReplaceLeavesPreviousFileAndReturnsFalse() {
        val folder = temp.newFolder("data")
        // results.txt is a directory, so the file cannot be moved onto it.
        File(folder, "results.txt").mkdir()
        val ok = writer.writeSnapshot(folder.path, listOf("x"), 1)
        assertFalse(ok)
        assertTrue(File(folder, "results.txt").isDirectory)
        assertFalse(File(folder, "results.txt.tmp").exists())
    }

    @Test
    fun resetResultsEmptiesResultsButKeepsBackups() {
        val folder = temp.newFolder("data")
        writer.writeSnapshot(folder.path, listOf("1#t#nextLap#"), 111)
        assertTrue(writer.resetResults(folder.path))
        assertEquals("", File(folder, "results.txt").readText())
        assertTrue(File(folder, "backup/111.txt").exists())
    }

    @Test
    fun folderSizeSumsEveryFile() {
        val folder = temp.newFolder("data")
        writer.writeSnapshot(folder.path, listOf("1#t#nextLap#"), 111)
        val expected = File(folder, "results.txt").length() + File(folder, "backup/111.txt").length()
        assertEquals(expected, writer.folderSizeBytes(folder.path))
    }

    @Test
    fun folderSizeIsZeroForMissingFolder() {
        assertEquals(0L, writer.folderSizeBytes(File(temp.root, "missing").path))
    }

    @Test
    fun sameStampKeepsBothBackupsInsteadOfOverwriting() {
        val folder = temp.newFolder("data")
        writer.writeSnapshot(folder.path, listOf("1#t#nextLap#"), 42)
        writer.writeSnapshot(folder.path, listOf("2#t#nextLap#"), 42)

        val backups =
            File(folder, "backup")
                .listFiles()
                .orEmpty()
                .map { it.name }
                .filter { it.endsWith(".txt") }
                .sorted()
        assertEquals(listOf("42-1.txt", "42.txt"), backups)
        assertEquals("1#t#nextLap#\n", File(folder, "backup/42.txt").readText())
        assertEquals("2#t#nextLap#\n", File(folder, "backup/42-1.txt").readText())
    }

    @Test
    fun aRawLineCutShortStaysOnItsOwnLine() {
        val folder = Files.createTempDirectory("raw").toFile()
        File(folder, "chip_reads.txt").writeText("ABC123#0 10:00:0")
        assertTrue(BackupWriter().appendRaw(folder.path, "chip_reads.txt", listOf("DEF456#0 10:00:05.000#")))
        assertEquals(listOf("ABC123#0 10:00:0", "DEF456#0 10:00:05.000#"), File(folder, "chip_reads.txt").readLines())
    }

    @Test
    fun aFileThatCannotGoBackIsSaidSo() {
        val folder = Files.createTempDirectory("aside").toFile()
        File(folder, "start.txt").writeText("15#")
        val moved = checkNotNull(BackupWriter().moveAside(folder.path, listOf("start.txt"), 1L))
        // Something took its place meanwhile.
        File(folder, "start.txt").apply { mkdirs() }.resolve("in-the-way").writeText("x")
        assertFalse(BackupWriter().putBack(moved))
        assertEquals("15#", File(folder, "backup/start-1.txt").readText())
    }

    @Test
    fun theSidecarIsWrittenOnlyBesideAResultsFile() {
        val folder = temp.newFolder("data")
        assertTrue(writer.writeSidecar(folder.path, "priority=7\n"))
        assertFalse(File(folder, Sidecar.NAME).exists())

        writer.writeSnapshot(folder.path, listOf("1#t#nextLap#"), 1)
        assertTrue(writer.writeSidecar(folder.path, "priority=7\n"))
        assertEquals("priority=7\n", File(folder, Sidecar.NAME).readText())
        assertFalse(File(folder, "${Sidecar.NAME}.tmp").exists())
    }

    @Test
    fun aSidecarHoldingTheTextIsLeftAndOneDeletedComesBack() {
        val folder = temp.newFolder("data")
        writer.writeSnapshot(folder.path, listOf("1#t#nextLap#"), 1)
        val sidecar = File(folder, Sidecar.NAME)
        writer.writeSidecar(folder.path, "priority=7\n")
        sidecar.setLastModified(1_000L)

        assertTrue(writer.writeSidecar(folder.path, "priority=7\n"))
        assertEquals(1_000L, sidecar.lastModified())

        sidecar.delete()
        assertTrue(writer.writeSidecar(folder.path, "priority=7\n"))
        assertEquals("priority=7\n", sidecar.readText())
    }

    @Test
    fun aSidecarThatCannotBeWrittenIsSaidSo() {
        val folder = temp.newFolder("data")
        writer.writeSnapshot(folder.path, listOf("1#t#nextLap#"), 1)
        // A folder in its place, not empty, which no move replaces.
        File(folder, Sidecar.NAME).apply { mkdirs() }.resolve("in-the-way").writeText("x")
        assertFalse(writer.writeSidecar(folder.path, "priority=7\n"))
        assertEquals("1#t#nextLap#\n", File(folder, "results.txt").readText())
    }
}
