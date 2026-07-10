package com.gptoverlaybar.data

import android.content.Context
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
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

private val Context.promptDataStore by preferencesDataStore(name = "prompt_repository")

class DataStorePromptRepository(
    context: Context
) : PromptRepository {
    private val appContext = context.applicationContext
    private val categoriesKey = stringPreferencesKey("categories_json")
    private val schemaVersionKey = intPreferencesKey("schema_version")
    private val categoryListSerializer = ListSerializer(PromptCategory.serializer())
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override val categories: Flow<List<PromptCategory>> = flow {
        ensureSeeded()
        emitAll(
            appContext.promptDataStore.data
                .catch { tr ->
                    DebugLog.e("PromptRepository", "failed to read DataStore", tr)
                    emit(emptyPreferences())
                }
                .map { prefs -> PromptCategoryMerger.mergeByName(decodeCategories(prefs[categoriesKey])) }
                .distinctUntilChanged()
        )
    }

    override suspend fun upsertCategory(c: PromptCategory) {
        mutate("upsert category ${c.id}") { current ->
            val sanitized = c.copy(name = c.name.trim().ifBlank { "새 카테고리" })
            if (current.any { it.id == c.id }) {
                current.map { if (it.id == c.id) sanitized else it }
            } else {
                current + sanitized
            }
        }
    }

    override suspend fun deleteCategory(id: String) {
        mutate("delete category $id") { current ->
            current.filterNot { it.id == id }
        }
    }

    override suspend fun upsertItem(categoryId: String, item: PromptItem) {
        mutate("upsert item ${item.id} in $categoryId") { current ->
            current.map { category ->
                if (category.id != categoryId) {
                    category
                } else {
                    val sanitized = item.copy(
                        name = item.name.trim().ifBlank { "새 프롬프트" },
                        prompt = item.prompt.trim()
                    )
                    val nextItems = if (category.items.any { it.id == item.id }) {
                        category.items.map { if (it.id == item.id) sanitized else it }
                    } else {
                        category.items + sanitized
                    }
                    category.copy(items = nextItems)
                }
            }
        }
    }

    override suspend fun deleteItem(categoryId: String, itemId: String) {
        mutate("delete item $itemId in $categoryId") { current ->
            current.map { category ->
                if (category.id == categoryId) {
                    category.copy(items = category.items.filterNot { it.id == itemId })
                } else {
                    category
                }
            }
        }
    }

    private suspend fun ensureSeeded() {
        appContext.promptDataStore.edit { prefs ->
            val raw = prefs[categoriesKey]
            val currentVersion = prefs[schemaVersionKey] ?: 0
            val current = if (raw.isNullOrBlank()) seedCategories else decodeCategories(raw)
            val withBuiltIns = if (currentVersion < CURRENT_SCHEMA_VERSION) {
                mergeBuiltInSequences(current)
            } else {
                current
            }
            val migrated = PromptCategoryMerger.mergeByName(withBuiltIns)
            if (raw.isNullOrBlank() || migrated != current || currentVersion < CURRENT_SCHEMA_VERSION) {
                prefs[categoriesKey] = encodeCategories(migrated)
                prefs[schemaVersionKey] = CURRENT_SCHEMA_VERSION
                DebugLog.d(
                    "PromptRepository",
                    "seed/migration applied version=$CURRENT_SCHEMA_VERSION categories=${current.size}->${migrated.size}"
                )
            }
        }
    }

    private fun mergeBuiltInSequences(current: List<PromptCategory>): List<PromptCategory> {
        val english = current.firstOrNull { it.id == BuiltInSequences.WORD_CARD_3_CATEGORY_ID }
        if (english == null) return current + englishCategory
        if (english.items.any { it.id == BuiltInSequences.WORD_CARD_3_ITEM_ID }) return current
        return current.map { category ->
            if (category.id == english.id) category.copy(items = category.items + wordCard3Item) else category
        }
    }

    private suspend fun mutate(
        description: String,
        transform: (List<PromptCategory>) -> List<PromptCategory>
    ) {
        try {
            appContext.promptDataStore.edit { prefs ->
                val current = PromptCategoryMerger.mergeByName(decodeCategories(prefs[categoriesKey]))
                val next = PromptCategoryMerger.mergeByName(transform(current))
                prefs[categoriesKey] = encodeCategories(next)
                DebugLog.d("PromptRepository", "$description; categories=${next.size}")
            }
        } catch (tr: Throwable) {
            DebugLog.e("PromptRepository", "failed to $description", tr)
            throw tr
        }
    }

    private fun decodeCategories(raw: String?): List<PromptCategory> {
        if (raw.isNullOrBlank()) {
            return seedCategories
        }
        return try {
            json.decodeFromString(categoryListSerializer, raw)
        } catch (tr: Throwable) {
            DebugLog.e("PromptRepository", "failed to decode categories; using seed", tr)
            seedCategories
        }
    }

    private fun encodeCategories(categories: List<PromptCategory>): String {
        return json.encodeToString(categoryListSerializer, categories)
    }

    private companion object {
        const val CURRENT_SCHEMA_VERSION = 3

        val wordCard3Item = PromptItem(
            id = BuiltInSequences.WORD_CARD_3_ITEM_ID,
            name = "단카3",
            prompt = WordCard3Prompts.defaultStageOnePrompt
        )

        val englishCategory = PromptCategory(
            id = BuiltInSequences.WORD_CARD_3_CATEGORY_ID,
            name = "영어",
            items = listOf(wordCard3Item)
        )

        val seedCategories = listOf(
            PromptCategory(
                id = "math",
                name = "수학",
                items = listOf(
                    PromptItem(
                        id = "math-bull-exploration",
                        name = "황소개탐",
                        prompt = "첨부한 화면의 수학 문제를 단계별로 풀이해줘."
                    )
                )
            ),
            englishCategory,
        )
    }
}
