package com.thesystem.ai.security

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stores API secrets encrypted with an AES-256 key held in the Android Keystore.
 * Secrets are never written to Room, logs, resources or build config.
 * Note: a client-side key can never be guaranteed secret against an attacker with enough access to the device.
 */
@Singleton
class KeyVault @Inject constructor(@ApplicationContext private val ctx: Context) {
    private val prefs by lazy {
        val master = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            ctx, "secure_api_keys", master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun put(id: Long, secret: String) { prefs.edit().putString("k$id", secret.trim()).apply() }
    fun get(id: Long): String? = prefs.getString("k$id", null)
    fun remove(id: Long) { prefs.edit().remove("k$id").apply() }
}
