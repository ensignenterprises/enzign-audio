package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.apis.EbooksApi
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.http.Streaming

class EbookStreamingTest {
    @Test
    fun retrofitDoesNotBufferTheWholeBook() {
        val content = EbooksApi::class.java.declaredMethods.single { it.name == "getEbookContent" }
        assertTrue(content.isAnnotationPresent(Streaming::class.java))
    }
}
