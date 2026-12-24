package com.ensignenterprises.audio.licenses

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.platform.LocalAppFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LicensesScreenTest {
    @get:Rule val rule = createComposeRule()

    private val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets

    @Test
    fun theAppCarriesEveryLicenseItLists() {
        for (document in LicenseDocument.entries) {
            val text = assets.open(document.file).use { it.readBytes().decodeToString() }
            assertTrue(document.title, licenseParagraphs(text).size > 1)
        }
    }

    @Test
    fun aRowOpensItsDocument() {
        var opened = ""
        rule.setContent { LicensesScreen { key, _ -> opened = key } }
        rule.onNodeWithText("Go libraries").performClick()
        assertEquals(LicenseDocument.GO.key, opened)
    }

    @Test
    fun aDocumentShowsItsText() {
        rule.setContent {
            CompositionLocalProvider(LocalAppFiles provides { assets.open(it) }) { LicenseText("APACHE") }
        }
        val text = hasText("Apache License", substring = true)
        rule.waitUntil(5_000) { rule.onAllNodes(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
