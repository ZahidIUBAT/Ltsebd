package com.zahid.voice

import android.content.Context
import android.content.SharedPreferences

/**
 * User toggles for keyboard behaviour, edited in MainActivity /
 * [ImeSettingsActivity] and read by [VoiceKeyboardService] on every input
 * start: word suggestions, autocorrect on Space, key-press preview,
 * haptics. Booleans default on; clipboard retention defaults to 7 days.
 */
object KeyboardPrefs {

    private const val PREFS = "ltsebd_keyboard"
    private const val KEY_SUGGESTIONS = "suggestions"
    private const val KEY_AUTOCORRECT = "autocorrect"
    private const val KEY_PREVIEW = "key_preview"
    private const val KEY_HAPTICS = "haptics"
    private const val KEY_DICT_LANG = "dictation_lang"
    private const val KEY_CLIP_RETENTION = "clip_retention_days"

    fun suggestions(context: Context): Boolean = prefs(context).getBoolean(KEY_SUGGESTIONS, true)
    fun autocorrect(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTOCORRECT, true)
    fun keyPreview(context: Context): Boolean = prefs(context).getBoolean(KEY_PREVIEW, true)
    fun haptics(context: Context): Boolean = prefs(context).getBoolean(KEY_HAPTICS, true)

    fun setSuggestions(context: Context, value: Boolean) = put(KEY_SUGGESTIONS, context, value)
    fun setAutocorrect(context: Context, value: Boolean) = put(KEY_AUTOCORRECT, context, value)
    fun setKeyPreview(context: Context, value: Boolean) = put(KEY_PREVIEW, context, value)
    fun setHaptics(context: Context, value: Boolean) = put(KEY_HAPTICS, context, value)

    /** Standalone-dictation language chosen in MainActivity (bn/en/de). */
    fun dictationLang(context: Context): Lang {
        val code = prefs(context).getString(KEY_DICT_LANG, Lang.BN.code)
        return Lang.fromCode(code) ?: Lang.BN
    }

    fun setDictationLang(context: Context, lang: Lang) {
        prefs(context).edit().putString(KEY_DICT_LANG, lang.code).apply()
    }

    /** Clipboard retention in days; 0 = keep forever. Default 7. */
    fun clipRetentionDays(context: Context): Int =
        prefs(context).getInt(KEY_CLIP_RETENTION, 7)

    fun setClipRetentionDays(context: Context, days: Int) {
        prefs(context).edit().putInt(KEY_CLIP_RETENTION, days).apply()
    }

    private fun put(key: String, context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(key, value).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
