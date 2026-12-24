package com.ensignenterprises.audio.connection

/** How a request reaches the paired server. */
internal enum class Route { HOME, AWAY }

/**
 * Chooses between the home LAN and the tailcat tunnel (ADR 0015): home first,
 * away when home doesn't answer. While away it rechecks home in the
 * background at most every [recheckMillis], and a network change or a failed
 * tunnel forgets the choice, so the next request tries home again.
 *
 * [probeHome] blocks, so call [select] off the main thread.
 */
internal class RouteSelector(
    private val hasHome: Boolean,
    private val hasAway: Boolean,
    private val probeHome: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val background: (Runnable) -> Unit = { Thread(it, "home-recheck").apply { isDaemon = true }.start() },
    private val recheckMillis: Long = RECHECK_MILLIS,
) {
    init {
        require(hasHome || hasAway)
    }

    private val lock = Any()

    @Volatile private var current: Route? = null
    private var homeCheckedAt = 0L
    private var generation = 0 // bumped when a choice is forgotten
    private var rechecking = false

    /** The route in use, or null before the first request of a pairing that has both. */
    val chosen
        get() =
            when {
                !hasAway -> Route.HOME
                !hasHome -> Route.AWAY
                else -> current
            }

    fun select(): Route =
        when {
            !hasAway -> Route.HOME
            !hasHome -> Route.AWAY
            else -> current?.also { if (it == Route.AWAY) recheckHomeLater() } ?: choose()
        }

    private fun choose(): Route =
        synchronized(lock) {
            current ?: (if (probeHome()) Route.HOME else Route.AWAY).also {
                homeCheckedAt = now()
                current = it
            }
        }

    /** Reports that [route] failed a request, so the next one may choose again. */
    fun failed(route: Route) {
        synchronized(lock) {
            if (current != route) return
            generation++
            if (route == Route.HOME && hasAway) {
                current = Route.AWAY
                homeCheckedAt = now()
            } else {
                current = null
            }
        }
    }

    /** The device changed networks: the next request tries home first. */
    fun networkChanged() {
        synchronized(lock) {
            generation++
            current = null
        }
    }

    private fun recheckHomeLater() {
        val started: Int
        synchronized(lock) {
            if (rechecking || now() - homeCheckedAt < recheckMillis) return
            rechecking = true
            homeCheckedAt = now()
            started = generation
        }
        background {
            val home =
                try {
                    probeHome()
                } finally {
                    synchronized(lock) { rechecking = false }
                }
            synchronized(lock) {
                if (home && generation == started && current == Route.AWAY) current = Route.HOME
            }
        }
    }

    private companion object {
        const val RECHECK_MILLIS = 60_000L
    }
}
