package com.ensignenterprises.audio.connection

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteSelectorTest {
    private var clock = 0L
    private var homeUp = true
    private var probes = 0
    private val queued = mutableListOf<Runnable>()

    private fun selector(
        hasHome: Boolean = true,
        hasAway: Boolean = true,
    ) = RouteSelector(
        hasHome,
        hasAway,
        probeHome = {
            probes++
            homeUp
        },
        now = { clock },
        background = { queued += it },
        recheckMillis = 1_000,
    )

    @Test
    fun singleRouteNeedsNoProbe() {
        assertEquals(Route.HOME, selector(hasAway = false).select())
        assertEquals(Route.AWAY, selector(hasHome = false).select())
        assertEquals(0, probes)
    }

    @Test
    fun homeFirstThenAwayThenBackHome() {
        val routes = selector()
        assertEquals(Route.HOME, routes.select())
        assertEquals(Route.HOME, routes.select())
        assertEquals(1, probes)

        homeUp = false
        routes.failed(Route.HOME) // the request at home failed: go away without probing again
        assertEquals(Route.AWAY, routes.select())
        assertEquals(1, probes)

        clock += 500 // too soon to recheck
        routes.select()
        assertEquals(0, queued.size)
        clock += 600
        homeUp = true
        assertEquals(Route.AWAY, routes.select()) // recheck runs in the background
        assertEquals(1, queued.size)
        queued.removeAt(0).run()
        assertEquals(Route.HOME, routes.select())
    }

    @Test
    fun networkChangeOrFailedTunnelTriesHomeFirst() {
        homeUp = false
        val routes = selector()
        assertEquals(Route.AWAY, routes.select())
        homeUp = true
        routes.networkChanged()
        assertEquals(Route.HOME, routes.select())

        homeUp = false
        routes.networkChanged()
        assertEquals(Route.AWAY, routes.select())
        homeUp = true
        routes.failed(Route.AWAY)
        assertEquals(Route.HOME, routes.select())
    }

    @Test
    fun staleRecheckDoesNotOverrideANewerChoice() {
        homeUp = false
        val routes = selector()
        routes.select()
        clock += 2_000
        routes.select() // queues a recheck
        routes.networkChanged()
        homeUp = false
        assertEquals(Route.AWAY, routes.select())
        homeUp = true
        queued.removeAt(0).run() // finished after the network changed
        assertEquals(Route.AWAY, routes.select())
    }
}
