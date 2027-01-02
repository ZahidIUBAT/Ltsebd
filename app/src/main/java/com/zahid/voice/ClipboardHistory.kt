package com.zahid.voice

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Clipboard history shared by the app, the floating popup and the keyboard
 * (all run in this app's process, so SharedPreferences is enough).
 *
 * Entries are added whenever LtsEBD itself copies text (popup auto-copy,
 * app Copy button) and whenever the in-keyboard clipboard panel is opened
 * (the current system clipboard becomes the newest entry when the IME is
 * foreground and may read it). Most-recent-first, de-duplicated, capped;
 * each entry carries a timestamp so [purgeOlderThan] can enforce the
 * retention setting from the keyboard settings screen. Storage format is
 * a JSON array of {"t": text, "ts": epochMs} (v1.0.6 plain strings are
 * migrated on read with ts = load time).
 */
object ClipboardHistory {

    private const val PREFS = "ltsebd_clipboard"
    private const val KEY_ITEMS = "items_json"
    private const val MAX_ITEMS = 30
    private const val MAX_CHARS = 2000
    private const val DAY_MS = 86_400_000L

    fun load(context: Context): List<String> = loadEntries(context).map { it.first }

    fun add(context: Context, text: String?) {
        val clean = text?.trim().orEmpty()
        if (clean.isEmpty()) return
        val entries = loadEntries(context).toMutableList()
        entries.removeAll { it.first == clean }
        entries.add(0, clean.take(MAX_CHARS) to System.currentTimeMillis())
        while (entries.size > MAX_ITEMS) entries.removeAt(entries.lastIndex)
        save(context, entries)
    }

    fun remove(context: Context, text: String) {
        save(context, loadEntries(context).filter { it.first != text })
    }

    /** Drops entries older than [days] days (0 = keep forever). */
    fun purgeOlderThan(context: Context, days: Int) {
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() - days.toLong() * DAY_MS
        val entries = loadEntries(context)
        val kept = entries.filter { it.second >= cutoff }
        if (kept.size != entries.size) save(context, kept)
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

    private fun loadEntries(context: Context): List<Pair<String, Long>> {
        val raw = prefs(context).getString(KEY_ITEMS, null) ?: return emptyList()
        val now = System.currentTimeMillis()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                when (val item = array.opt(i)) {
                    is JSONObject -> item.optString("t")
                        .takeIf { it.isNotBlank() }
                        ?.let { it to item.optLong("ts", now) }
                    is String -> item.takeIf { it.isNotBlank() }?.let { it to now }
                    else -> null
                }
            }
        } catch (t: Throwable) {
            emptyList()
        }
    }

    private fun save(context: Context, entries: List<Pair<String, Long>>) {
        val array = JSONArray()
        entries.forEach { (text, ts) ->
            array.put(JSONObject().put("t", text).put("ts", ts))
        }
        prefs(context).edit().putString(KEY_ITEMS, array.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
