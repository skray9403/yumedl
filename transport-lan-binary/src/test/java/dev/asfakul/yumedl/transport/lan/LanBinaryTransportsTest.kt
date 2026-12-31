package dev.asfakul.yumedl.transport.lan

import dev.asfakul.yumedl.network.InMemoryCredentialVault
import dev.asfakul.yumedl.network.SecretBox
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

class LanBinaryTransportsTest {

    @Test
    fun tofuHostKeyPinningAcceptsFirstPinMatchesRepeatAndAbortsOnMismatch() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val vault = InMemoryCredentialVault(SecretBox { key })
        val store = TofuHostKeyPinStore(vault)

        val hostKeyV1 = "ssh-ed25519-real-server-key".toByteArray()
        val hostKeyMitm = "ssh-ed25519-attacker-key".toByteArray()

        assertTrue(store.verifyOrPrompt("nas.local", 22, "ssh-ed25519", hostKeyV1, true) is TofuVerifyResult.TrustedNewHost)
        assertTrue(store.verifyOrPrompt("nas.local", 22, "ssh-ed25519", hostKeyV1, false) is TofuVerifyResult.VerifiedMatch)
        assertTrue(store.verifyOrPrompt("nas.local", 22, "ssh-ed25519", hostKeyMitm, false) is TofuVerifyResult.HostKeyMismatch)
    }

    @Test(expected = IllegalArgumentException::class)
    fun smbPolicyForbidsAnonymousGuestFallback() {
        SmbHardeningPolicy.requireNonGuestAuth(username = "", password = "")
    }

    @Test
    fun smbPolicyBuildsHardenedSmb2And3Config() {
        val config = SmbHardeningPolicy.createHardenedConfig()
        assertTrue(config.isSigningRequired)
        assertTrue(config.isEncryptData)
    }
}
