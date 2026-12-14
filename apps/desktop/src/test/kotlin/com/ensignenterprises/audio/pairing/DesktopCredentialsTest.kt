package com.ensignenterprises.audio.pairing

import com.sun.jna.Platform
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopCredentialsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun preferExecutableInAbsolutePathAndFallBackToUsrBin() {
        assumeTrue(Platform.isLinux())
        val tool = folder.newFile("secret-tool")
        val path = ":.:relative:${folder.root.absolutePath}"
        assertEquals("/usr/bin/secret-tool", secretTool(path))
        assertTrue(tool.setExecutable(true))
        assertEquals(tool.absolutePath, secretTool(path))
        assertEquals("/usr/bin/secret-tool", secretTool(null))
    }

    @Test
    fun savedRecordsMustBeHomePairings() {
        val home = """{"address":"https://192.0.2.10:8090","pin":"${"A".repeat(43)}","credential":"${"Q".repeat(42)}A"}"""
        assertNotNull(decodeHomeRecord(home).lan)
        val remote = """{"version":2,"remote":{"address":"tcMAIN","deviceKey":"privkey:k"},"pending":{"fingerprint":"AAAA-BBBB-CCCC-DDDD","sinceMillis":1}}"""
        assertThrows(IllegalArgumentException::class.java) { decodeHomeRecord(remote) }
    }
}
