package com.ensignenterprises.audio.platform

import org.junit.Assert.assertNotEquals
import org.junit.Test

class DesktopStorageTest {
    @Test
    fun windowsDataIsNotInTheFolderTheInstallerDeletes() {
        assertNotEquals(System.getProperty("enzign.package"), WINDOWS_DATA_FOLDER)
    }
}
