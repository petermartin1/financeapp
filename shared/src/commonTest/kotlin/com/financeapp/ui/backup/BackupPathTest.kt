package com.financeapp.ui.backup

import kotlin.test.Test
import kotlin.test.assertEquals

class BackupPathTest {
    @Test
    fun `a backup saved without its extension gets it so it can be chosen for restore`() {
        assertEquals("/b/December backup.fabackup", backupPathWithExtension("/b/December backup") { false })
        assertEquals("/b/v1.2.fabackup", backupPathWithExtension("/b/v1.2") { false })
        assertEquals("/b/x.FABACKUP", backupPathWithExtension("/b/x.FABACKUP") { true })
    }

    @Test
    fun `adding the extension never replaces a file the user wasn't asked about`() {
        val taken = setOf("/b/x.fabackup", "/b/x (2).fabackup")
        assertEquals("/b/x (3).fabackup", backupPathWithExtension("/b/x") { it in taken })
    }
}
