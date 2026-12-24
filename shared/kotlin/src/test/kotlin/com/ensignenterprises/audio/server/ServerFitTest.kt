package com.ensignenterprises.audio.server

import com.ensignenterprises.audio.api.models.SystemInfo
import com.ensignenterprises.audio.connection.ServerFit
import com.ensignenterprises.audio.connection.message
import com.ensignenterprises.audio.connection.serverFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerFitTest {
    private fun server(
        revision: Int?,
        versions: List<String> = listOf("v1"),
    ) = SystemInfo("Enzign Archive", "1.0.0", versions, emptyList(), revision)

    @Test
    fun acceptsServersFromBeforeTheyReportedARevision() {
        assertEquals(ServerFit.OK, serverFit(server(revision = null)))
        assertEquals(ServerFit.OK, serverFit(server(revision = 7)))
    }

    @Test
    fun noticesAServerThatLacksWhatTheAppNeeds() {
        assertEquals(ServerFit.SERVER_TOO_OLD, serverFit(server(revision = null), needed = 1))
        assertEquals(ServerFit.SERVER_TOO_OLD, serverFit(server(revision = 1), needed = 2))
        assertEquals(ServerFit.OK, serverFit(server(revision = 2), needed = 2))
    }

    @Test
    fun noticesAServerThatDroppedThisAppsVersion() {
        assertEquals(ServerFit.APP_TOO_OLD, serverFit(server(revision = 9, versions = listOf("v2"))))
    }

    @Test
    fun tellsOnlyTheOwnerToUpdateTheServer() {
        assertNull(ServerFit.OK.message(owner = true))
        assertNull(ServerFit.NO_ANSWER.message(owner = true))
        assertTrue(ServerFit.SERVER_TOO_OLD.message(owner = true)!!.contains("Update the server"))
        assertTrue(ServerFit.SERVER_TOO_OLD.message(owner = false)!!.contains("Ask its owner"))
    }
}
