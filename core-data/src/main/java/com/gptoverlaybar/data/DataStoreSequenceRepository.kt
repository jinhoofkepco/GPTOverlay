package com.gptoverlaybar.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.gptoverlaybar.debug.DebugLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

private val Context.sequenceDataStore by preferencesDataStore(name = "sequence_repository")

class DataStoreSequenceRepository(context: Context) : SequenceRepository {
    private val appContext = context.applicationContext
    private val currentRunKey = stringPreferencesKey("current_run_json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override val currentRun: Flow<SequenceRun?> = appContext.sequenceDataStore.data
        .map { prefs -> prefs[currentRunKey]?.let(::decodeRun) }
        .catch { tr ->
            DebugLog.e("SequenceRepository", "failed to read current run", tr)
            emit(null)
        }
        .distinctUntilChanged()

    override suspend fun saveRun(run: SequenceRun) {
        try {
            appContext.sequenceDataStore.edit { prefs ->
                prefs[currentRunKey] = json.encodeToString(SequenceRun.serializer(), run)
            }
            DebugLog.d(
                "SequenceRepository",
                "run saved id=${run.id} status=${run.status} candidates=${run.candidates.size} cards=${run.cards.size}"
            )
        } catch (tr: Throwable) {
            DebugLog.e("SequenceRepository", "failed to save run id=${run.id}", tr)
            throw tr
        }
    }

    override suspend fun clearRun() {
        try {
            appContext.sequenceDataStore.edit { prefs -> prefs.remove(currentRunKey) }
            DebugLog.d("SequenceRepository", "current run cleared")
        } catch (tr: Throwable) {
            DebugLog.e("SequenceRepository", "failed to clear current run", tr)
            throw tr
        }
    }

    private fun decodeRun(raw: String): SequenceRun? = try {
        json.decodeFromString(SequenceRun.serializer(), raw)
    } catch (tr: Throwable) {
        DebugLog.e("SequenceRepository", "failed to decode current run", tr)
        null
    }
}
