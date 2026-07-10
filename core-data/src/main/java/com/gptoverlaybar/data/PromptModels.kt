package com.gptoverlaybar.data

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable data class PromptItem(val id: String, val name: String, val prompt: String)
@Serializable data class PromptCategory(val id: String, val name: String, val items: List<PromptItem>)

interface PromptRepository {
    val categories: Flow<List<PromptCategory>>
    suspend fun upsertCategory(c: PromptCategory)
    suspend fun deleteCategory(id: String)
    suspend fun upsertItem(categoryId: String, item: PromptItem)
    suspend fun deleteItem(categoryId: String, itemId: String)
}
