package com.ensignenterprises.audio.library

import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.connection.DeviceConnection
import retrofit2.HttpException
import java.net.HttpURLConnection.HTTP_NOT_FOUND

/**
 * Shows what this device kept from the last visit at once, and then what the
 * server has now if that is different. Returns false with nothing to show.
 * [gone] is for what it showed that is no longer on the server.
 */
internal suspend fun <T : Any> DeviceConnection.savedFirst(
    load: suspend (LibraryApi) -> T,
    gone: () -> Unit = {},
    show: (T) -> Unit,
): Boolean {
    val saved = savedLibrary?.let { api -> loadLibrary { load(api) } }
    saved?.let(show)
    var missing = false
    val current =
        loadLibrary {
            try {
                load(library)
            } catch (error: HttpException) {
                missing = error.code() == HTTP_NOT_FOUND
                throw error
            }
        }
    if (missing) gone()
    if (current != null && current != saved) show(current)
    return current != null || (saved != null && !missing)
}
