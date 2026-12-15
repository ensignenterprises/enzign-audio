package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.apis.UploadsApi
import com.ensignenterprises.audio.api.infrastructure.ApiClient
import com.ensignenterprises.audio.api.infrastructure.Serializer
import okhttp3.OkHttpClient
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory
import java.time.Duration

private val UPLOAD_TIMEOUT = Duration.ofMinutes(2)

/** The uploads API, which sends raw chunks and may take minutes away from home. */
internal fun uploadsApi(
    baseUrl: String,
    client: OkHttpClient,
): UploadsApi =
    ApiClient(
        baseUrl = baseUrl,
        callFactory =
            client
                .newBuilder()
                .writeTimeout(UPLOAD_TIMEOUT)
                .readTimeout(UPLOAD_TIMEOUT)
                .build(),
        converterFactories =
            listOf(FileBodies, ScalarsConverterFactory.create(), MoshiConverterFactory.create(Serializer.moshi)),
    ).createService(UploadsApi::class.java)
