package com.himangshu.agnigarhlogin

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Saved settings. The password is encrypted with a key kept in the Android Keystore. */
class Config(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("agnigarh_cfg", Context.MODE_PRIVATE)

    var username: String
        get() = p.getString("username", "") ?: ""
        set(v) = p.edit().putString("username", v).apply()

    var password: String
        get() = Crypto.decrypt(p.getString("password_enc", "") ?: "")
        set(v) = p.edit().putString("password_enc", Crypto.encrypt(v)).apply()

    var portalUrl: String
        get() = p.getString("portal_url", DEFAULT_PORTAL) ?: DEFAULT_PORTAL
        set(v) = p.edit().putString("portal_url", v).apply()

    /** Session length shown on the portal page (seconds). */
    var refreshSeconds: Int
        get() = p.getInt("refresh_seconds", 1200)
        set(v) = p.edit().putInt("refresh_seconds", v).apply()

    /** Refresh this many seconds before the session ends. */
    val refreshMargin: Int get() = p.getInt("refresh_margin", 60)

    /** How often to check the connection (seconds). */
    val checkEvery: Int get() = p.getInt("check_every", 30)

    var verifySsl: Boolean
        get() = p.getBoolean("verify_ssl", false)
        set(v) = p.edit().putBoolean("verify_ssl", v).apply()

    var startOnBoot: Boolean
        get() = p.getBoolean("start_on_boot", true)
        set(v) = p.edit().putBoolean("start_on_boot", v).apply()

    val hasCreds: Boolean
        get() = username.isNotEmpty() && !p.getString("password_enc", "").isNullOrEmpty()

    /** Milliseconds between refreshes. */
    val periodMs: Long get() = maxOf(60, refreshSeconds - refreshMargin) * 1000L

    companion object {
        const val DEFAULT_PORTAL = "https://agnigarh.iitg.ac.in:1442/login?"
    }
}

object Crypto {
    private const val ALIAS = "agnigarh_pw_key"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return kg.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv + ct, Base64.NO_WRAP)
    }

    fun decrypt(enc: String): String {
        if (enc.isEmpty()) return ""
        return try {
            val all = Base64.decode(enc, Base64.NO_WRAP)
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
            String(c.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        }
    }
}
