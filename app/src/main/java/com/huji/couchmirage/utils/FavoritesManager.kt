package com.huji.couchmirage.utils

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

object FavoritesManager {
    private const val PREF_NAME = "couch_mirage_favorites"
    private const val KEY_FAVORITES = "favorite_ids"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    fun addFavorite(context: Context, id: String) {
        val favorites = getFavorites(context).toMutableSet()
        favorites.add(id)
        getPrefs(context).edit {
            putStringSet(KEY_FAVORITES, favorites)
        }
    }

    fun removeFavorite(context: Context, id: String) {
        val favorites = getFavorites(context).toMutableSet()
        favorites.remove(id)
        getPrefs(context).edit {
            putStringSet(KEY_FAVORITES, favorites)
        }
    }

    fun isFavorite(context: Context, id: String): Boolean {
        return getFavorites(context).contains(id)
    }

    fun getFavorites(context: Context): Set<String> {
        val prefs = getPrefs(context)
        return prefs.getStringSet(KEY_FAVORITES, emptySet()) ?: emptySet()
    }
    
    fun toggleFavorite(context: Context, id: String): Boolean {
        return if (isFavorite(context, id)) {
            removeFavorite(context, id)
            false // Removed
        } else {
            addFavorite(context, id)
            true // Added
        }
    }
}
