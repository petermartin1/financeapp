package com.financeapp.data.fileimport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class WatchedFilesTest {

    @Test
    fun `a fingerprint depends on the contents only`() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", fileFingerprint("abc"))
        assertNotEquals(fileFingerprint("abc"), fileFingerprint("abd"))
    }

    @Test
    fun `names of the same account's downloads share a key whatever their dates`() {
        val key = sourceKeyForFileName("Chase1234_Activity20260101_20260131_20260201.CSV")
        assertEquals(key, sourceKeyForFileName("Chase1234_Activity20260201_20260228_20260301 (2).csv"))
        assertNotEquals(key, sourceKeyForFileName("Chase9876_Activity20260201_20260228_20260301.csv"))
        assertEquals(sourceKeyForFileName("acct-4455 2026-01-31.qif"), sourceKeyForFileName("acct-4455 2026-02-28.qif"))
        assertEquals(sourceKeyForFileName("acct-4455 01-31-2026.qif"), sourceKeyForFileName("acct-4455 02-28-2026.qif"))
    }

    @Test
    fun `a name that doesn't tell accounts apart has no key`() {
        for (name in listOf("transactions.csv", "export (3).qif", "activity_20260131.csv", "Statement 2026.csv", "stmt 12-27-2026.csv")) {
            assertNull(sourceKeyForFileName(name), name)
        }
    }
}
