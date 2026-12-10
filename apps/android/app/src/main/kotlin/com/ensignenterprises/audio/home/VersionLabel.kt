package com.ensignenterprises.audio.home

/** Formats the installed build for display, so beta testers can tell builds apart. */
fun versionLabel(
    versionName: String?,
    versionCode: Long,
): String = "${versionName ?: "unknown"} ($versionCode)"
