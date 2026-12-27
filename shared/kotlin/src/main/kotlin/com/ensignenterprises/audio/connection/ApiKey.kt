package com.ensignenterprises.audio.connection

/**
 * A Compose key for a server API. Retrofit's proxies aren't equal even to themselves, so as a key
 * on its own [api] looks new on every recomposition and restarts whatever it guards.
 */
internal fun apiKey(api: Any?): Any = SameApi(api)

private class SameApi(
    private val api: Any?,
) {
    override fun equals(other: Any?): Boolean = other is SameApi && other.api === api

    override fun hashCode(): Int = System.identityHashCode(api)
}
