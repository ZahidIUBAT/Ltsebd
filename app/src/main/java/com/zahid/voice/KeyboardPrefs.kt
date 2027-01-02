package com.zahid.voice

import android.content.Context
import android.content.SharedPreferences

/**
 * User toggles for keyboard behaviour, edited in MainActivity and read by
 * [VoiceKeyboardService] on every input start:
 * word suggestions, autocorrect on Space, key-press preview, haptics.
 * All default on (the v1.0.5 behaviour).
 */
object KeyboardPrefs {

    private const val PREFS = "ltsebd_keyboard"
    private const val KEY_SUGGESTIONS = "suggestions"
    private const val KEY_AUTOCORRECT = "autocorrect"
    private const val KEY_PREVIEW = "key_preview"
    private const val KEY_HAPTICS = "haptics"

    fun suggestions(context: Context): Boolean = prefs(context).getBoolean(KEY_SUGGESTIONS, true)
    fun autocorrect(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTOCORRECT, true)
    fun keyPreview(context: Context): Boolean = prefs(context).getBoolean(KEY_PREVIEW, true)
    fun haptics(context: Context): Boolean = prefs(context).getBoolean(KEY_HAPTICS, true)

    fun setSuggestions(context: Context, value: Boolean) = put(KEY_SUGGESTIONS, context, value)
    fun setAutocorrect(context: Context, value: Boolean) = put(KEY_AUTOCORRECT, context, value)
    fun setKeyPreview(context: Context, value: Boolean) = put(KEY_PREVIEW, context, value)
    fun setHaptics(context: Context, value: Boolean) = put(KEY_HAPTICS, context, value)

    private fun put(key: String, context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(key, value).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
