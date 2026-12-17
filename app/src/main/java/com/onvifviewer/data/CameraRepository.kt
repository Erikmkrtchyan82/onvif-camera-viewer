package com.onvifviewer.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.cameraStore by preferencesDataStore(name = "cameras")

/** CRUD over saved cameras: metadata in DataStore, passwords in [SecretStore]. */
class CameraRepository(context: Context, private val secrets: SecretStore) {

    private val store = context.applicationContext.cameraStore
    private val key = stringPreferencesKey("cameras_json")

    val cameras: Flow<List<Camera>> = store.data.map { Camera.listFromJson(it[key]) }

    suspend fun get(id: String): Camera? = cameras.first().firstOrNull { it.id == id }

    fun password(camera: Camera): String = secrets.getPassword(camera.passwordAlias)

    fun newId(): String = UUID.randomUUID().toString()

    /**
     * Insert or update. [password] == null keeps the stored password (edit without retyping).
     */
    suspend fun save(camera: Camera, password: String?) {
        if (password != null) secrets.putPassword(camera.passwordAlias, password)
        store.edit { prefs ->
            val list = Camera.listFromJson(prefs[key]).toMutableList()
            val i = list.indexOfFirst { it.id == camera.id }
            if (i >= 0) list[i] = camera else list += camera
            prefs[key] = Camera.listToJson(list)
        }
    }

    suspend fun delete(id: String) {
        store.edit { prefs ->
            val list = Camera.listFromJson(prefs[key])
            list.firstOrNull { it.id == id }?.let { secrets.remove(it.passwordAlias) }
            prefs[key] = Camera.listToJson(list.filterNot { it.id == id })
        }
    }
}
