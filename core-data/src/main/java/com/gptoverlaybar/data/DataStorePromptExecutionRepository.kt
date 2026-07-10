package com.gptoverlaybar.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.gptoverlaybar.debug.DebugLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.promptExecutionDataStore by preferencesDataStore(name = "prompt_execution_repository")

class DataStorePromptExecutionRepository(context: Context) : PromptExecutionRepository {
    private val appContext = context.applicationContext
    private val configsKey = stringPreferencesKey("configs_json")
    private val serializer = ListSerializer(PromptExecutionConfig.serializer())
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override val configs: Flow<List<PromptExecutionConfig>> = flow {
        ensureSeeded()
        emitAll(
            appContext.promptExecutionDataStore.data
                .map { prefs -> decode(prefs[configsKey]) }
                .catch { tr ->
                    DebugLog.e("PromptExecutionRepository", "failed to read configs", tr)
                    emit(PromptExecutionDefaults.seeded)
                }
                .distinctUntilChanged()
        )
    }

    override suspend fun upsert(config: PromptExecutionConfig) {
        mutate("upsert ${config.promptItemId}") { current ->
            if (current.any { it.promptItemId == config.promptItemId }) {
                current.map { if (it.promptItemId == config.promptItemId) config else it }
            } else {
                current + config
            }
        }
    }

    override suspend fun delete(promptItemId: String) {
        mutate("delete $promptItemId") { current ->
            current.filterNot { it.promptItemId == promptItemId }
        }
    }

    private suspend fun ensureSeeded() {
        appContext.promptExecutionDataStore.edit { prefs ->
            if (prefs[configsKey].isNullOrBlank()) {
                prefs[configsKey] = encode(PromptExecutionDefaults.seeded)
                DebugLog.d("PromptExecutionRepository", "seeded configs=${PromptExecutionDefaults.seeded.size}")
            }
        }
    }

    private suspend fun mutate(
        description: String,
        transform: (List<PromptExecutionConfig>) -> List<PromptExecutionConfig>,
    ) {
        try {
            appContext.promptExecutionDataStore.edit { prefs ->
                val next = transform(decode(prefs[configsKey]))
                prefs[configsKey] = encode(next)
                DebugLog.d("PromptExecutionRepository", "$description configs=${next.size}")
            }
        } catch (tr: Throwable) {
            DebugLog.e("PromptExecutionRepository", "failed to $description", tr)
            throw tr
        }
    }

    private fun decode(raw: String?): List<PromptExecutionConfig> {
        if (raw.isNullOrBlank()) return PromptExecutionDefaults.seeded
        return runCatching { json.decodeFromString(serializer, raw) }
            .getOrElse { tr ->
                DebugLog.e("PromptExecutionRepository", "failed to decode configs", tr)
                PromptExecutionDefaults.seeded
            }
    }

    private fun encode(configs: List<PromptExecutionConfig>): String =
        json.encodeToString(serializer, configs)

}
