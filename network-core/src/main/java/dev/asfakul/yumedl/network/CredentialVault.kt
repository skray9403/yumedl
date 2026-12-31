package dev.asfakul.yumedl.network

import android.content.Context
import android.content.SharedPreferences

interface CredentialStore {
    fun putSecret(profileId: String, field: String, secret: String): Boolean
    fun getSecret(profileId: String, field: String): String?
    fun removeProfile(profileId: String)
}

class CredentialVault(
    private val prefs: SharedPreferences,
    private val secretBox: SecretBox = SecretBox.Default,
) : CredentialStore {

    override fun putSecret(profileId: String, field: String, secret: String): Boolean {
        val sealed = secretBox.seal(secret) ?: return false
        prefs.edit().putString(keyFor(profileId, field), sealed).apply()
        return true
    }

    override fun getSecret(profileId: String, field: String): String? {
        val stored = prefs.getString(keyFor(profileId, field), null) ?: return null
        if (!secretBox.isSealed(stored)) return null
        return secretBox.open(stored)
    }

    override fun removeProfile(profileId: String) {
        val prefix = "$profileId::"
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        editor.apply()
    }

    private fun keyFor(profileId: String, field: String): String = "$profileId::$field"

    companion object {
        const val PREFS_NAME = "yumedl_vault"

        fun create(context: Context): CredentialVault {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return CredentialVault(prefs)
        }
    }
}

class InMemoryCredentialVault(
    private val secretBox: SecretBox,
) : CredentialStore {
    private val map = LinkedHashMap<String, String>()

    override fun putSecret(profileId: String, field: String, secret: String): Boolean {
        val sealed = secretBox.seal(secret) ?: return false
        map["$profileId::$field"] = sealed
        return true
    }

    override fun getSecret(profileId: String, field: String): String? {
        val stored = map["$profileId::$field"] ?: return null
        return secretBox.open(stored)
    }

    override fun removeProfile(profileId: String) {
        val prefix = "$profileId::"
        map.keys.removeAll { it.startsWith(prefix) }
    }

    fun rawStoredValue(profileId: String, field: String): String? = map["$profileId::$field"]
}
