package com.ensignenterprises.audio.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportLimitTest {
    @Test
    fun aRecordingIsMeasuredFromItsOwnFirstTimestamp() {
        val limit = ImportLimit()
        assertFalse(limit.passed(35_000_000))
        assertFalse(limit.passed(45_000_000))
        assertTrue(limit.passed(68_000_000))
    }
}
