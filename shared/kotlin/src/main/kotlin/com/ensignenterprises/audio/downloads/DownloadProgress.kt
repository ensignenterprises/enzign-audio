package com.ensignenterprises.audio.downloads

/** How far one collection is. */
internal data class DownloadProgress(
    val done: Int,
    val total: Int,
    val missing: Int,
    val bytes: Long,
) {
    val finished get() = done + missing == total
}

internal fun SavedLibrary.progress(key: String): DownloadProgress? {
    val saved = collection(key)?.tracks?.mapNotNull { tracks[it] } ?: return null
    return DownloadProgress(
        done = saved.count { it.state == SavedState.DONE },
        total = saved.size,
        missing = saved.count { it.state == SavedState.MISSING },
        bytes = saved.sumOf { it.bytes },
    )
}

internal fun DownloadProgress.label(): String =
    when {
        !finished -> "$done of $total downloaded"
        missing > 0 -> "$done of $total downloaded; the server no longer has the rest"
        else -> "Downloaded"
    }

internal fun Hold.message(): String =
    when (this) {
        Hold.NO_CONNECTION -> "Waiting for your server. Downloads go on when it can be reached."
        Hold.MOBILE_DATA -> "Waiting for Wi-Fi."
        Hold.NO_SPACE -> "There isn’t enough free space on this device."
        Hold.SERVER_TROUBLE -> "Your server couldn’t send some tracks. The app will try again later."
    }

private const val KILO = 1000.0

internal fun fileSize(bytes: Long): String {
    val megabytes = bytes / KILO / KILO
    return when {
        bytes == 0L -> "0 MB"
        megabytes < 1 -> "Under 1 MB"
        megabytes < KILO -> "%.0f MB".format(megabytes)
        else -> "%.1f GB".format(megabytes / KILO)
    }
}
