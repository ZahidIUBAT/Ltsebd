package com.zahid.voice

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import org.json.JSONArray

/**
 * Small clipboard history shared by the app, the floating popup and the
 * keyboard (all run in this app's process, so SharedPreferences is enough).
 *
 * Entries are added whenever LtsEBD itself copies text (popup auto-copy,
 * app Copy button) and whenever the in-keyboard clipboard panel is opened
 * (the current system clipboard becomes the newest entry when the IME is
 * foreground and may read it). Most-recent-first, de-duplicated, capped.
 */
object ClipboardHistory {

    private const val PREFS = "ltsebd_clipboard"
    private const val KEY_ITEMS = "items_json"
    private const val MAX_ITEMS = 12
    private const val MAX_CHARS = 2000

    fun load(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_ITEMS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                array.optString(i).takeIf { it.isNotBlank() }
            }
        } catch (t: Throwable) {
            emptyList()
        }
    }

    fun add(context: Context, text: String?) {
        val clean = text?.trim().orEmpty()
        if (clean.isEmpty()) return
        val items = load(context).toMutableList()
        items.removeAll { it == clean }
        items.add(0, clean.take(MAX_CHARS))
        while (items.size > MAX_ITEMS) items.removeAt(items.lastIndex)
        save(context, items)
    }

    fun remove(context: Context, text: String) {
        save(context, load(context).filter { it != text })
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_ITEMS).apply()
    }

    /** Current system clipboard text, or null when unreadable/empty. */
    fun currentClipText(context: Context): String? {
        return try {
            val clipboard =
                context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    ?: return null
            val clip: ClipData = clipboard.primaryClip ?: return null
            if (clip.itemCount <= 0) return null
            clip.getItemAt(0).coerceToText(context)?.toString()
                ?.takeIf { it.isNotBlank() }
        } catch (t: Throwable) {
            null
        }
    }

    /** Fold the current system clipboard into the history (panel open / IME foreground). */
    fun addCurrentClipboard(context: Context) {
        currentClipText(context)?.let { add(context, it) }
    }

    private fun save(context: Context, items: List<String>) {
        val array = JSONArray()
        items.forEach { array.put(it) }
        prefs(context).edit().putString(KEY_ITEMS, array.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
