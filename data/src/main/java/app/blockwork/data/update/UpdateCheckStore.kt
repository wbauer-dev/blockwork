package app.blockwork.data.update

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.updateCheckDataStore: DataStore<Preferences> by preferencesDataStore(name = "update_check")

data class UpdateCheckState(
    /** Opt-in: off until the user switches it on in Settings. */
    val enabled: Boolean = false,
    /** Epoch milliseconds of the last check that reached GitHub; null = never. */
    val lastCheckedAt: Long? = null,
    /** Latest release seen on GitHub, e.g. "v0.9.0", and its release page. */
    val latestTag: String? = null,
    val latestUrl: String? = null,
    /** The release the user hid the notice for ("Later"). */
    val dismissedTag: String? = null,
    /** Why the last check failed; null after a successful one. */
    val lastError: String? = null,
)

@Singleton
class UpdateCheckStore @Inject constructor(@ApplicationContext private val context: Context) {
    private object Keys {
        val ENABLED = booleanPreferencesKey("enabled")
        val LAST_CHECKED_AT = longPreferencesKey("last_checked_at")
        val LATEST_TAG = stringPreferencesKey("latest_tag")
        val LATEST_URL = stringPreferencesKey("latest_url")
        val DISMISSED_TAG = stringPreferencesKey("dismissed_tag")
        val LAST_ERROR = stringPreferencesKey("last_error")
    }

    private val store get() = context.updateCheckDataStore

    val state: Flow<UpdateCheckState> = store.data.map { p ->
        UpdateCheckState(
            enabled = p[Keys.ENABLED] ?: false,
            lastCheckedAt = p[Keys.LAST_CHECKED_AT],
            latestTag = p[Keys.LATEST_TAG],
            latestUrl = p[Keys.LATEST_URL],
            dismissedTag = p[Keys.DISMISSED_TAG],
            lastError = p[Keys.LAST_ERROR],
        )
    }.distinctUntilChanged()

    suspend fun setEnabled(enabled: Boolean) {
        store.edit { it[Keys.ENABLED] = enabled }
    }

    /** A check reached GitHub; [tag]/[url] null when the repository has no release. */
    suspend fun recordResult(checkedAt: Long, tag: String?, url: String?) {
        store.edit {
            it[Keys.LAST_CHECKED_AT] = checkedAt
            if (tag != null) it[Keys.LATEST_TAG] = tag else it.remove(Keys.LATEST_TAG)
            if (url != null) it[Keys.LATEST_URL] = url else it.remove(Keys.LATEST_URL)
            it.remove(Keys.LAST_ERROR)
        }
    }

    /** The last known release is kept, so a failed check does not hide a notice already shown. */
    suspend fun recordError(message: String) {
        store.edit { it[Keys.LAST_ERROR] = message }
    }

    suspend fun dismiss(tag: String) {
        store.edit { it[Keys.DISMISSED_TAG] = tag }
    }
}
