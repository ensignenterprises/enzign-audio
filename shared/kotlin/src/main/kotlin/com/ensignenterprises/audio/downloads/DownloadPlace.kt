package com.ensignenterprises.audio.downloads

import java.io.File

/** Where this app keeps downloads, with a folder for each saved server, and the platform's rules for them. */
internal class DownloadPlace(
    val folder: File,
    val rules: DownloadRules = DownloadRules(),
) {
    fun of(pairing: String) = DownloadPlace(folder.resolve(pairing), rules)

    fun remove(pairing: String) {
        folder.resolve(pairing).deleteRecursively()
    }

    /** An app closed midway can leave a removed server's folder. */
    fun sweep(pairings: Set<String>) {
        folder
            .listFiles()
            .orEmpty()
            .filter { it.name !in pairings }
            .forEach(File::deleteRecursively)
    }
}
