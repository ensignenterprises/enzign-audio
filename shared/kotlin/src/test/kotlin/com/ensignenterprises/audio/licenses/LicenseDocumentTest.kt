package com.ensignenterprises.audio.licenses

import org.junit.Assert.assertEquals
import org.junit.Test

class LicenseDocumentTest {
    @Test
    fun joinsWrappedLinesAndKeepsListsAndHeadingsApart() {
        val text =
            """
            MIT License

            Permission is hereby granted, free of charge, to any person obtaining a copy
            of this software and associated documentation files, to deal in the Software
            without restriction.

              * Redistributions of source code must retain the above copyright notice, this
                list of conditions.
              * Neither the name of the project may be used to endorse products derived from
                it.
            """.trimIndent().replace("\n", "\r\n")

        assertEquals(
            listOf(
                "MIT License",
                "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and " +
                    "associated documentation files, to deal in the Software without restriction.",
                "* Redistributions of source code must retain the above copyright notice, this list of conditions.\n" +
                    "* Neither the name of the project may be used to endorse products derived from it.",
            ),
            licenseParagraphs(text),
        )
    }

    @Test
    fun keepsShortLinesSuchAsModuleNamesOnTheirOwn() {
        assertEquals(listOf("github.com/a/b\ngithub.com/c/d"), licenseParagraphs("github.com/a/b\ngithub.com/c/d\n\n\n"))
    }
}
