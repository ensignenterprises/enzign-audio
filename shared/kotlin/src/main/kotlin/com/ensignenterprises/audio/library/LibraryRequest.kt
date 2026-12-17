package com.ensignenterprises.audio.library

import com.squareup.moshi.JsonDataException
import retrofit2.HttpException
import java.io.IOException

internal suspend fun <T> loadLibrary(request: suspend () -> T): T? =
    try {
        request()
    } catch (_: IOException) {
        null
    } catch (_: HttpException) {
        null
    } catch (_: JsonDataException) {
        null
    }
