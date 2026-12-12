package com.financeapp.security

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.*

/** TODO 0.47: key files must be replaced durably (fsync + atomic move) so a power cut can't empty them. */
class DurableFileTest {

    private lateinit var dir: File

    @BeforeTest fun setUp() { dir = Files.createTempDirectory("durable").toFile() }
    @AfterTest fun tearDown() { dir.deleteRecursively() }

    @Test
    fun `writing creates the folder and the file with exactly the given bytes`() {
        val target = File(dir, "nested/a.txt")
        DurableFile.write(target, "hello".toByteArray())
        assertEquals("hello", target.readText())
    }

    @Test
    fun `writing again replaces the file and leaves no temp files behind`() {
        val target = File(dir, "a.txt")
        DurableFile.write(target, "first".toByteArray())
        DurableFile.write(target, "second".toByteArray())
        assertEquals("second", target.readText())
        assertEquals(listOf("a.txt"), dir.list()!!.toList())
    }

    @Test
    fun `a backup copy mirrors the latest content`() {
        val target = File(dir, "a.txt")
        DurableFile.write(target, "first".toByteArray(), keepBackup = true)
        DurableFile.write(target, "second".toByteArray(), keepBackup = true)
        assertEquals("second", File(dir, "a.txt.bak").readText())
        assertEquals(setOf("a.txt", "a.txt.bak"), dir.list()!!.toSet())
    }

    @Test
    fun `owner-only files are private on POSIX`() {
        val target = File(dir, "a.txt")
        DurableFile.write(target, "x".toByteArray(), ownerOnly = true, keepBackup = true)
        if (Files.getFileAttributeView(target.toPath(), PosixFileAttributeView::class.java) != null) {
            val ownerRw = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
            assertEquals(ownerRw, Files.getPosixFilePermissions(target.toPath()))
            assertEquals(ownerRw, Files.getPosixFilePermissions(File(dir, "a.txt.bak").toPath()))
        }
    }
}
