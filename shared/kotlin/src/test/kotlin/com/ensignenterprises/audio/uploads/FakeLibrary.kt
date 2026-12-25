package com.ensignenterprises.audio.uploads

import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.UploadsApi
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.Upload
import com.ensignenterprises.audio.api.models.UploadFolder
import com.ensignenterprises.audio.api.models.UploadPolicy
import com.ensignenterprises.audio.api.models.UploadRequest
import kotlinx.coroutines.CompletableDeferred
import okhttp3.RequestBody
import java.io.File
import java.io.FileNotFoundException
import java.lang.reflect.Proxy
import java.time.OffsetDateTime

/** Takes whole files, and like the real library doesn't store one path twice. */
internal class FakeLibrary : UploadsApi {
    val stored = mutableListOf<String>()
    val canceled = mutableListOf<String>()

    /** Set to keep the next file from finishing. */
    var gate: CompletableDeferred<Unit>? = null
    private val requests = mutableListOf<UploadRequest>()

    private fun upload(
        id: String,
        offset: Long,
        existing: Boolean? = null,
    ): Upload {
        val request = requests[id.toInt()]
        return Upload(
            id = id,
            rootId = request.rootId,
            path = path(request),
            propertySize = request.propertySize,
            offset = offset,
            completed = existing != null,
            expiresAt = OffsetDateTime.MAX,
            indexed = existing?.let { true },
            existing = existing,
        )
    }

    private fun path(request: UploadRequest) = "${request.folder}/${request.fileName}"

    override suspend fun createUpload(uploadRequest: UploadRequest): Upload {
        requests += uploadRequest
        return upload("${requests.lastIndex}", 0)
    }

    override suspend fun appendUpload(
        uploadOffset: Long,
        uploadId: String,
        body: RequestBody,
    ) = upload(uploadId, uploadOffset + body.contentLength())

    override suspend fun getUpload(uploadId: String) = error("unused")

    override suspend fun completeUpload(uploadId: String): Upload {
        gate?.await()
        val path = path(requests[uploadId.toInt()])
        val existing = path in stored
        if (!existing) stored += path
        return upload(uploadId, requests[uploadId.toInt()].propertySize, existing)
    }

    override suspend fun cancelUpload(uploadId: String) {
        canceled += path(requests[uploadId.toInt()])
    }

    override suspend fun getUploadPolicy() =
        UploadPolicy(
            allowed = true,
            maxFileBytes = 1_000,
            chunkBytes = 100,
            folders = listOf(MUSIC, UploadFolder("s", "Audiobooks", LibraryKind.spoken, listOf(".mp3", ".m4b"))),
        )

    companion object {
        val MUSIC = UploadFolder("m", "Music", LibraryKind.music, listOf(".mp3"))

        /** Nothing here follows a scan. */
        val noScans =
            Proxy.newProxyInstance(LibraryApi::class.java.classLoader, arrayOf(LibraryApi::class.java)) { _, method, _ ->
                error("${method.name} is unused")
            } as LibraryApi
    }
}

/** A chosen file that exists until [gone]. */
internal class FakeFile(
    override val name: String,
    override val folders: List<String> = emptyList(),
    override val reference: String? = name,
    private val gone: Boolean = false,
) : UploadSource {
    override val size = 10L

    override fun open(offset: Long) = if (gone) throw FileNotFoundException(name) else ByteArray(10).inputStream()
}

internal class FakeAccess(
    private val limit: Int = Int.MAX_VALUE,
    private val gone: Set<String> = emptySet(),
) : ImportAccess {
    var released = 0

    override fun keep(references: Collection<String>) = references.take(limit).toSet()

    override fun reopen(
        reference: String,
        name: String,
        size: Long,
    ) = FakeFile(name, reference = reference, gone = reference in gone)

    override fun release() {
        released++
    }
}

internal fun File.savedNames(): List<String> =
    if (!exists()) emptyList() else Regex(""""name":"([^"]*)"""").findAll(readText()).map { it.groupValues[1] }.toList()
