package com.gptoverlaybar.overlay

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.gptoverlaybar.debug.DebugLog
import kotlinx.coroutines.flow.first

private val Context.overlaySelectionDataStore by preferencesDataStore(name = "overlay_selection")

internal data class OverlaySelection(val categoryId: String?, val itemId: String?)

internal class OverlaySelectionStore(private val context: Context) {
    suspend fun read(): OverlaySelection {
        return try {
            val preferences = context.overlaySelectionDataStore.data.first()
            OverlaySelection(
                categoryId = preferences[KEY_CATEGORY_ID],
                itemId = preferences[KEY_ITEM_ID],
            ).also {
                DebugLog.d(
                    "OverlaySelection",
                    "restored category=${it.categoryId.orEmpty()} item=${it.itemId.orEmpty()}"
                )
            }
        } catch (tr: Throwable) {
            DebugLog.e("OverlaySelection", "failed to read selection", tr)
            OverlaySelection(null, null)
        }
    }

    suspend fun save(selection: OverlaySelection) {
        try {
            context.overlaySelectionDataStore.edit { preferences ->
                selection.categoryId?.let { preferences[KEY_CATEGORY_ID] = it }
                    ?: preferences.remove(KEY_CATEGORY_ID)
                selection.itemId?.let { preferences[KEY_ITEM_ID] = it }
                    ?: preferences.remove(KEY_ITEM_ID)
            }
            DebugLog.d(
                "OverlaySelection",
                "saved category=${selection.categoryId.orEmpty()} item=${selection.itemId.orEmpty()}"
            )
        } catch (tr: Throwable) {
            DebugLog.e("OverlaySelection", "failed to save selection", tr)
        }
    }

    private companion object {
        val KEY_CATEGORY_ID = stringPreferencesKey("category_id")
        val KEY_ITEM_ID = stringPreferencesKey("item_id")
    }
}
