package dev.asfakul.yumedl.transport.lan

import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import dev.asfakul.yumedl.network.CredentialStore
import java.security.MessageDigest
import java.util.Base64

object SmbHardeningPolicy {
    fun createHardenedConfig(): SmbConfig = SmbConfig.builder()
        .withDialects(
            SMB2Dialect.SMB_3_1_1,
            SMB2Dialect.SMB_3_0_2,
            SMB2Dialect.SMB_3_0,
            SMB2Dialect.SMB_2_1,
            SMB2Dialect.SMB_2_0_2,
        )
        .withSigningRequired(true)
        .withEncryptData(true)
        .build()

    fun requireNonGuestAuth(username: String, password: String, domain: String? = null): AuthenticationContext {
        require(username.isNotBlank()) { "Anonymous/guest SMB fallback is disabled by security policy" }
        require(password.isNotEmpty()) { "Empty SMB password is not permitted" }
        return AuthenticationContext(username, password.toCharArray(), domain)
    }
}

sealed interface TofuVerifyResult {
    data class TrustedNewHost(val sha256Fingerprint: String) : TofuVerifyResult
    data class VerifiedMatch(val sha256Fingerprint: String) : TofuVerifyResult
    data class HostKeyMismatch(val expectedFingerprint: String, val actualFingerprint: String) : TofuVerifyResult
}

class TofuHostKeyPinStore(
    private val credentialStore: CredentialStore,
) {
    fun verifyOrPrompt(
        host: String,
        port: Int,
        keyType: String,
        rawHostKeyBytes: ByteArray,
        userApprovedNewHost: Boolean,
    ): TofuVerifyResult {
        val fingerprint = sha256Fingerprint(rawHostKeyBytes)
        val profileKey = "sftp_tofu::$host:$port"
        val existing = credentialStore.getSecret(profileKey, keyType)
        if (existing == null) {
            if (userApprovedNewHost) credentialStore.putSecret(profileKey, keyType, fingerprint)
            return TofuVerifyResult.TrustedNewHost(fingerprint)
        }
        return if (existing == fingerprint) {
            TofuVerifyResult.VerifiedMatch(fingerprint)
        } else {
            TofuVerifyResult.HostKeyMismatch(expectedFingerprint = existing, actualFingerprint = fingerprint)
        }
    }

    companion object {
        fun sha256Fingerprint(rawKey: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(rawKey)
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        }
    }
}
