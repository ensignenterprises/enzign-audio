package com.ensignenterprises.audio.platform

import com.ensignenterprises.audio.licenses.LicenseDocument
import com.ensignenterprises.audio.licenses.licenseParagraphs
import org.junit.Assert.assertTrue
import org.junit.Test

class AppFilesTest {
    // The narration files, with their own licenses, are beside the packaged app rather than in the jar.
    @Test
    fun theJarCarriesEveryLicenseOfItsOwn() {
        val own = LicenseDocument.entries.filter { it.file.startsWith("licenses/") }
        assertTrue(own.isNotEmpty())
        for (document in own) {
            val text = openAppFile(document.file).use { it.readBytes().decodeToString() }
            assertTrue(document.title, licenseParagraphs(text).size > 5)
        }
    }
}
