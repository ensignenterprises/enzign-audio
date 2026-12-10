package com.ensignenterprises.audio.home

import org.junit.Assert.assertEquals
import org.junit.Test

class VersionLabelTest {
    @Test
    fun showsNameAndCode() {
        assertEquals("1.2.0 (42)", versionLabel("1.2.0", 42))
    }

    @Test
    fun handlesMissingName() {
        assertEquals("unknown (7)", versionLabel(null, 7))
    }
}
