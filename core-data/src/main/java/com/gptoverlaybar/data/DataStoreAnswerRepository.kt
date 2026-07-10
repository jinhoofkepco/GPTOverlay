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
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.answerDataStore by preferencesDataStore(name = "answer_repository")

class DataStoreAnswerRepository(context: Context) : AnswerRepository {
    private val appContext = context.applicationContext
    private val answersKey = stringPreferencesKey("answers_json")
    private val serializer = ListSerializer(AnswerRecord.serializer())
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override val answers: Flow<List<AnswerRecord>> = appContext.answerDataStore.data
        .map { prefs -> decode(prefs[answersKey]) }
        .catch { tr ->
            DebugLog.e("AnswerRepository", "failed to read answers", tr)
            emit(emptyList())
        }
        .distinctUntilChanged()

    override suspend fun upsert(answer: AnswerRecord) {
        mutate("upsert ${answer.id}") { current ->
            (listOf(answer) + current.filterNot { it.id == answer.id })
                .sortedByDescending { it.createdAtEpochMs }
                .take(MAX_ANSWERS)
        }
    }

    override suspend fun delete(id: String) {
        mutate("delete $id") { current -> current.filterNot { it.id == id } }
    }

    override suspend fun clear() {
        mutate("clear") { emptyList() }
    }

    private suspend fun mutate(
        description: String,
        transform: (List<AnswerRecord>) -> List<AnswerRecord>,
    ) {
        try {
            appContext.answerDataStore.edit { prefs ->
                val next = transform(decode(prefs[answersKey]))
                prefs[answersKey] = json.encodeToString(serializer, next)
                DebugLog.d("AnswerRepository", "$description answers=${next.size}")
            }
        } catch (tr: Throwable) {
            DebugLog.e("AnswerRepository", "failed to $description", tr)
            throw tr
        }
    }

    private fun decode(raw: String?): List<AnswerRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(serializer, raw) }
            .getOrElse { tr ->
                DebugLog.e("AnswerRepository", "failed to decode answers", tr)
                emptyList()
            }
    }

    private companion object {
        const val MAX_ANSWERS = 50
    }
}
