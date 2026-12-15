package com.ensignenterprises.audio.connection

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import retrofit2.Converter
import retrofit2.Retrofit
import java.io.File
import java.lang.reflect.Type

/**
 * Sends a [File] parameter as an application/octet-stream body. The generated
 * client types appendUpload's binary chunk as a File (ADR 0004).
 */
internal object FileBodies : Converter.Factory() {
    private val octetStream = "application/octet-stream".toMediaType()

    override fun requestBodyConverter(
        type: Type,
        parameterAnnotations: Array<out Annotation>,
        methodAnnotations: Array<out Annotation>,
        retrofit: Retrofit,
    ): Converter<*, RequestBody>? = if (type == File::class.java) fileBody else null

    private val fileBody = Converter<File, RequestBody> { it.asRequestBody(octetStream) }
}
