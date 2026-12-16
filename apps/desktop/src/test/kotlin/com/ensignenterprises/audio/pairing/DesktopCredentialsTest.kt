package com.ensignenterprises.audio.pairing

import com.sun.jna.Platform
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    fun desktopIndexRoundTripsWithoutContainingCredentialMaterial() {
        val home = fixtureHome()
        val directory = folder.root.toPath()
        val entry = home.savedPairing()
        val index = PairingIndex(listOf(entry), entry.id)
        val store = DesktopCredentials(directory)
        assertNull(store.readIndex())
        store.writeIndex(index)
        assertEquals(index, DesktopCredentials(directory).readIndex())
        val stored = directory.resolve("saved-pairings.json").toFile().readText()
        assertFalse(stored.contains(requireNotNull(home.lan).credential))
        assertFalse(stored.contains(home.lan.pin))
    }

    @Test
    fun windowsMovesLegacyHomeToASeparateDpapiRecord() = runBlocking {
        assumeTrue(Platform.isWindows())
        val home = fixtureHome()
        val directory = folder.root.toPath()
        val store = DesktopCredentials(directory)
        store.write(LEGACY_PAIRING_ID, home)
        val repository = PairingRepository(store, this, HomeOnlyTunnels, readProfile = { null })
        withTimeout(5_000) { repository.state.first { it is PairingState.Connected } }
        val id = requireNotNull(repository.saved.value.activeId)
        assertNull(store.read(LEGACY_PAIRING_ID))
        assertEquals(home, DesktopCredentials(directory).read(id))
        assertTrue(directory.resolve("$id.dat").toFile().isFile)
    }

    private fun fixtureHome() =
        decodeHomeRecord("""{"address":"https://192.0.2.10:8090","pin":"${"A".repeat(43)}","credential":"${"Q".repeat(42)}A"}""")

    @Test
    fun savedRecordsMustBeHomePairings() {
        val home = """{"address":"https://192.0.2.10:8090","pin":"${"A".repeat(43)}","credential":"${"Q".repeat(42)}A"}"""
        assertNotNull(decodeHomeRecord(home).lan)
        val remote = """{"version":2,"remote":{"address":"tcMAIN","deviceKey":"privkey:k"},"pending":{"fingerprint":"AAAA-BBBB-CCCC-DDDD","sinceMillis":1}}"""
        assertThrows(IllegalArgumentException::class.java) { decodeHomeRecord(remote) }
    }
}
