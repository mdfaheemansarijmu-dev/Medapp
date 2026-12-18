package com.example

import com.example.utils.DownloadManagerHelper
import org.junit.Assert.*
import org.junit.Test

class ReleaseSafetyTest {
    @Test fun storageIsStableAndAccountSpecific() {
        val a = AccountScope.storage("db", "student/a")
        assertEquals(a, AccountScope.storage("db", "student/a"))
        assertNotEquals(a, AccountScope.storage("db", "student/b"))
        assertNotEquals(a, AccountScope.storage("db", null))
        assertFalse(a.contains("/"))
    }

    @Test fun onlyOfficialAssetsAreAccepted() {
        val official = "https://github.com/mdfaheemansarijmu-dev/Medapp/releases/download/v3.6.0/MedPulse.apk"
        assertTrue(DownloadManagerHelper.approvedRelease(official))
        for (url in listOf(official.replace("https:", "http:"), official.replace("Medapp","Other"),
            official.replace("MedPulse.apk","app-debug.apk"), official + ".sha256")) {
            assertFalse(DownloadManagerHelper.approvedRelease(url))
        }
    }
}
