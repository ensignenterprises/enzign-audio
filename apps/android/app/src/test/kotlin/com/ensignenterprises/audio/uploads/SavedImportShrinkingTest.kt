package com.ensignenterprises.audio.uploads

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Moshi reads the saved list by its field names, which the release build renames unless told not to. */
class SavedImportShrinkingTest {
    @Test
    fun theReleaseBuildKeepsTheSavedList() {
        val rules = File("proguard-rules.pro").readLines()
        for (type in listOf(SavedImport::class.java, SavedImportList::class.java)) {
            assertTrue(type.name, "-keep class ${type.name} { *; }" in rules)
        }
    }
}
