package com.ensignenterprises.audio.reader

import com.ensignenterprises.audio.api.apis.EbooksApi
import okhttp3.RequestBody
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.http.Streaming

class EbookStreamingTest {
    @Test
    fun retrofitPassesBinaryUploadsThroughWithoutJsonConversion() {
        val upload = EbooksApi::class.java.declaredMethods.single { it.name == "uploadEbook" }
        assertTrue(RequestBody::class.java in upload.parameterTypes)
    }

    @Test
    fun retrofitDoesNotBufferTheWholeBook() {
        val content = EbooksApi::class.java.declaredMethods.single { it.name == "getEbookContent" }
        assertTrue(content.isAnnotationPresent(Streaming::class.java))
    }
}
