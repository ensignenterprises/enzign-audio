package com.ensignenterprises.audio.folders

import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.LibraryRoot
import com.ensignenterprises.audio.api.models.LibraryRootList
import com.ensignenterprises.audio.api.models.Problem
import com.squareup.moshi.JsonDataException
import retrofit2.HttpException
import java.io.IOException

/** What this device may do with the server's library folders. */
internal sealed interface FolderAccess {
    data object Loading : FolderAccess

    /** The paired profile is not an admin, so folder settings stay hidden. */
    data object NotOwner : FolderAccess

    data object Unavailable : FolderAccess

    data class Owner(
        val list: LibraryRootList,
    ) : FolderAccess
}

private const val FORBIDDEN = 403

/** Maps the result of listing library folders to what the app shows. */
internal fun folderAccess(result: Result<LibraryRootList>): FolderAccess =
    result.fold(
        onSuccess = { FolderAccess.Owner(it) },
        onFailure = {
            if (it is HttpException && it.code() == FORBIDDEN) FolderAccess.NotOwner else FolderAccess.Unavailable
        },
    )

/** Runs an API call and turns network, HTTP and decoding failures into a Result. */
internal suspend fun <T> folderRequest(request: suspend () -> T): Result<T> =
    try {
        Result.success(request())
    } catch (e: IOException) {
        Result.failure(e)
    } catch (e: HttpException) {
        Result.failure(e)
    } catch (e: JsonDataException) {
        Result.failure(e)
    }

/** The server's RFC 9457 detail for a failed request, if it sent one. */
internal fun problemDetail(error: Throwable): String? {
    val body = (error as? HttpException)?.response()?.errorBody()?.string() ?: return null
    return try {
        Serializer.moshi
            .adapter(Problem::class.java)
            .fromJson(body)
            ?.detail
            ?.takeIf { it.isNotBlank() }
    } catch (_: IOException) {
        null
    } catch (_: JsonDataException) {
        null
    }
}

internal fun List<LibraryRoot>.ofKind(kind: LibraryKind) = filter { it.kind == kind }
