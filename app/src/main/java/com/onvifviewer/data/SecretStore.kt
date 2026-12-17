package com.onvifviewer.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Camera passwords, encrypted with an Android Keystore-backed key. */
class SecretStore(context: Context) {

    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "camera_secrets",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    fun getPassword(alias: String): String = prefs.getString(alias, null).orEmpty()

    fun putPassword(alias: String, password: String) {
        prefs.edit().putString(alias, password).apply()
    }

    fun remove(alias: String) {
        prefs.edit().remove(alias).apply()
    }
}
