package com.gptoverlaybar.data

object PromptCategoryMerger {
    fun mergeByName(source: List<PromptCategory>): List<PromptCategory> {
        val merged = linkedMapOf<String, PromptCategory>()
        source.forEach { category ->
            val key = category.name.trim().lowercase()
            val existing = merged[key]
            if (existing == null) {
                merged[key] = category
            } else {
                val combinedItems = (existing.items + category.items).distinctBy { item ->
                    "${item.name.trim().lowercase()}|${item.prompt.trim()}"
                }
                merged[key] = existing.copy(items = combinedItems)
            }
        }
        return merged.values.toList()
    }
}
