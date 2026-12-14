package com.ensignenterprises.audio.folders

import com.ensignenterprises.audio.api.models.LibraryScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException
import java.time.OffsetDateTime

class FolderTrailTest {
    @Test
    fun upReturnsToTheFolderBeforeWithoutAListing() {
        val trail = FolderTrail().open("/srv").open("/srv/music").open("/srv/music/albums")
        assertEquals("/srv/music", trail.up().current)
        assertEquals("/srv", trail.up().up().current)
        assertNull(
            trail
                .up()
                .up()
                .up()
                .current,
        )
        assertNull(FolderTrail().up().current)
    }

    @Test
    fun savedFolderWithoutScanSaysSo() {
        val scan =
            LibraryScan(
                id = "scan",
                state = LibraryScan.State.running,
                startedAt = OffsetDateTime.parse("2026-12-14T00:00:00Z"),
                added = 0,
                updated = 0,
                removed = 0,
                unchanged = 0,
                skipped = 0,
                failedRoots = 0,
            )
        assertEquals(FolderNotice.ScanStarted, addNotice(Result.success(scan)))
        assertEquals(FolderNotice.SavedScanNotStarted, addNotice(Result.failure(IOException("offline"))))
    }
}
