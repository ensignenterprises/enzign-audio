package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.apis.EbooksApi
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ApiKeyTest {
    // A hand-written fake would hide this: only Retrofit's own proxy is unequal to itself.
    private fun api() = PairedOrigin.api(OkHttpClient()).createService(EbooksApi::class.java)

    @Test
    fun oneApiKeepsItsKeyAndAnotherGetsItsOwn() {
        val api = api()
        assertEquals(apiKey(api), apiKey(api))
        assertEquals(apiKey(api).hashCode(), apiKey(api).hashCode())
        assertNotEquals(apiKey(api), apiKey(api()))
        assertNotEquals(apiKey(api), apiKey(null))
        assertEquals(apiKey(null), apiKey(null))
    }
}
