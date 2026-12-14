package com.ensignenterprises.audio.library

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.URI

class PrivacyPolicyLinkTest {
    @Test
    fun policyIsTheHttpsPageOnTheCompanySite() {
        val link = URI(PRIVACY_POLICY_URL)
        assertEquals("https", link.scheme)
        assertEquals("ensignenterprises.com", link.host)
        assertEquals("/apps/enzign-audio/privacy/", link.path)
        assertEquals(null, link.query)
    }
}
