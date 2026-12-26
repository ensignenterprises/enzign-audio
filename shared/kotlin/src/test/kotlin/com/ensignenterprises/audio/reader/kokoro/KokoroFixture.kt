package com.ensignenterprises.audio.reader.kokoro

import java.io.File

internal val kokoroFixture = File(requireNotNull(System.getProperty("enzign.fixture.kokoro")))

/** The tables that ship with the apps. */
internal val kokoroTables =
    kokoroFixture.resolve("../../../tools/kokoro-english.tsv").normalize().useLines { EnglishTables(it) }
