package com.parzival.binocucom.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.parzival.binocucom.data.Connection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.connectionDataStore: DataStore<Preferences> by preferencesDataStore(name = "connection")

class ConnectionStore(
    private val context: Context,
    private val cipher: SecretCipher = AndroidKeystoreCipher(),
) {
    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val ENCRYPTED_TOKEN = stringPreferencesKey("encrypted_token")
    }

    /** Null when not paired, or when the stored token can't be decrypted. */
    val connection: Flow<Connection?> = context.connectionDataStore.data
        .map { prefs ->
            val url = prefs[Keys.SERVER_URL].orEmpty()
            val encrypted = prefs[Keys.ENCRYPTED_TOKEN].orEmpty()
            if (url.isEmpty() || encrypted.isEmpty()) {
                null
            } else {
                try {
                    Connection(url, cipher.decrypt(encrypted))
                } catch (_: Exception) {
                    null
                }
            }
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    suspend fun save(connection: Connection) {
        val encrypted = withContext(Dispatchers.IO) { cipher.encrypt(connection.token) }
        context.connectionDataStore.edit { prefs ->
            prefs[Keys.SERVER_URL] = connection.url
            prefs[Keys.ENCRYPTED_TOKEN] = encrypted
        }
    }

    suspend fun clear() {
        context.connectionDataStore.edit { it.clear() }
    }
}
