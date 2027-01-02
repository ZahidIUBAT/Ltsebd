package com.zahid.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import android.inputmethodservice.InputMethodService

/**
 * LtsEBD keyboard: a full Bangla-first IME with voice typing anywhere.
 *
 *  - Toolbar: mic toggle (voice dictation, live partials shown as composing
 *    text + in the preview strip), floating-mic overlay launch, keyboard
 *    switcher and hide.
 *  - Strip above the keys: clipboard history, cursor keys (long-press =
 *    line start/end), and up to 3 word suggestions from the on-device
 *    dictionary ([SuggestionEngine]); tapping a suggestion replaces the
 *    current word, and Space autocorrects one-edit typos. Undo (↩)
 *    reverses the last correction.
 *  - Layouts: BANGLA (vowels / consonants / matras + virama, so conjuncts
 *    like ক্ষ are typed as sequences; extra row: য় ড় ৎ ং ঃ ঁ ৳), ENGLISH
 *    (QWERTY + shift + numbers), SYMBOLS (incl. Bengali numerals ০-৯),
 *    EMOJI (category tabs + frequent), GERMAN (QWERTZ + ä ö ü ß).
 *    Bottom-left key cycles Bangla → English → Deutsch (long-press Space
 *    does the same); voice dictation follows the active layout's
 *    language. Colours follow the system light/dark mode. The Enter key
 *    shows the focused editor's action
 *    label (Send/Search/Done/...) when it declares one.
 *  - Voice: Bangla only (the sole bundled pack). Partials use
 *    `setComposingText`; finals `commitText`. Backspace deletes with
 *    long-press repeat; Enter sends a real ENTER key event so editor
 *    actions (search/send/newline) behave correctly.
 *
 * IMEs cannot request the microphone or overlay permissions themselves:
 * when missing, the user is sent to MainActivity / system settings
 * (Android 13-15 require exactly this user-grant flow).
 */
class VoiceKeyboardService : InputMethodService() {

    private enum class KbMode { BANGLA, ENGLISH, GERMAN, SYMBOLS, EMOJI }

    private enum class KbAction { SHIFT, BACKSPACE, SPACE, ENTER, MODE_EN, MODE_BN, MODE_SYM, MODE_CYCLE, EMOJI_FACES, EMOJI_FOOD, EMOJI_THINGS, EMOJI_FREQUENT, HIDE }

    private data class KeyDef(
        val label: String,
        val text: String? = null,
        val action: KbAction? = null,
        val weight: Float = 1f,
        val actionKey: Boolean = false
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val repeatHandler = Handler(Looper.getMainLooper())
    private var repeatRunnable: Runnable? = null

    @Volatile
    private var session: VoiceSession? = null

    private var mode: KbMode = KbMode.BANGLA
    private var shift = false
    private var composingActive = false
    private var enterLabel = "⏎"
    private var modeBeforeEmoji: KbMode = KbMode.BANGLA
    private var keyPreview: TextView? = null

    private lateinit var keysBox: LinearLayout
    private lateinit var previewText: TextView
    private var micButton: Button? = null
    private var suggestionButtons: List<Button> = emptyList()
    private var currentSuggestions: List<String> = emptyList()
    private var clipboardBox: LinearLayout? = null
    private var clipboardEntries: LinearLayout? = null
    private var prefsSuggestions = true
    private var prefsAutocorrect = true
    private var prefsPreview = true
    private var prefsHaptics = true
    private var themeDark = false
    private var voiceLang: Lang = Lang.BN
    private var emojiCategory = 0 // 0 faces, 1 food, 2 things, 3 frequent
    @Volatile
    private var dictating = false
    private var unloadRunnable: Runnable? = null
    private var rootView: View? = null
    private var toolbarView: LinearLayout? = null
    private var suggestionBoxView: LinearLayout? = null
    private val stripButtons = mutableListOf<Button>()
    private var undoButton: Button? = null
    private var undoWord: String? = null
    private var undoReplacement: String? = null
    private lateinit var keysFrame: FrameLayout

    // ------------------------------------------------------------ view setup

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#ECEFF1"))
        }
        rootView = root

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0E7C66"))
            val p = dp(6)
            setPadding(p, p, p, p)
        }

        toolbarView = toolbar

        micButton = Button(this).apply {
            isAllCaps = false
            text = "🎤"
            textSize = 18f
            setBackgroundResource(R.drawable.bg_chip)
            minimumWidth = 0
            minimumHeight = 0
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { toggleMic() }
        }
        val micParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        micParams.setMargins(0, 0, dp(6), 0)
        micButton?.layoutParams = micParams
        toolbar.addView(micButton)

        previewText = TextView(this).apply {
            hint = "Tap 🎤 — বলুন"
            setHintTextColor(Color.parseColor("#BFE3D8"))
            setTextColor(Color.WHITE)
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val previewParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        previewParams.setMargins(dp(4), 0, dp(4), 0)
        previewText.layoutParams = previewParams
        toolbar.addView(previewText)

        toolbar.addView(toolbarButton("😀") { toggleEmoji() })
        toolbar.addView(toolbarButton("Overlay") { launchOverlay() })
        toolbar.addView(toolbarButton("🌐") { showImePicker() })
        toolbar.addView(toolbarButton("⌄") { hideWindow() })

        // Suggestion strip + cursor/clipboard keys (always-visible row).
        val suggestionBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#F7FAFB"))
            val p = dp(4)
            setPadding(p, p, p, p)
        }

        suggestionBoxView = suggestionBox

        val clipToggle = stripButton("📋", "Clipboard history") { toggleClipboardPanel() }
        suggestionBox.addView(clipToggle)

        val leftButton = stripButton("◀", "Move cursor left (long-press: line start)") { moveCursorLeft() }
        leftButton.setOnLongClickListener {
            moveCursor(KeyEvent.KEYCODE_MOVE_HOME)
            true
        }
        suggestionBox.addView(leftButton)

        val rightButton = stripButton("▶", "Move cursor right (long-press: line end)") { moveCursorRight() }
        rightButton.setOnLongClickListener {
            moveCursor(KeyEvent.KEYCODE_MOVE_END)
            true
        }
        suggestionBox.addView(rightButton)

        undoButton = stripButton("↩", "Undo last correction") { performUndo() }
        undoButton?.visibility = View.INVISIBLE
        suggestionBox.addView(undoButton)

        suggestionButtons = (0 until 3).map { index ->
            val button = Button(this).apply {
                isAllCaps = false
                textSize = 15f
                setTextColor(Color.parseColor("#10222E"))
                setBackgroundColor(Color.TRANSPARENT)
                minimumWidth = 0
                minimumHeight = 0
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(4), 0, dp(4), 0)
                visibility = View.INVISIBLE
                setOnClickListener { view ->
                    if (prefsHaptics) {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    }
                    applySuggestionAt(index)
                }
            }
            val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            params.setMargins(dp(2), 0, dp(2), 0)
            button.layoutParams = params
            suggestionBox.addView(button)
            button
        }

        // Clipboard history panel (hidden until the clipboard key is tapped).
        clipboardBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#F7FAFB"))
            val p = dp(8)
            setPadding(p, p, p, p)
        }
        val clipHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val clipTitle = TextView(this).apply {
            text = "Clipboard"
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#10222E"))
        }
        clipTitle.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        clipHeader.addView(clipTitle)
        val clipClear = Button(this).apply {
            isAllCaps = false
            text = "Clear all"
            textSize = 13f
            minimumWidth = 0
            minimumHeight = 0
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                ClipboardHistory.clear(this@VoiceKeyboardService)
                rebuildClipboardPanel()
            }
        }
        clipHeader.addView(clipClear)
        clipboardBox?.addView(clipHeader)

        clipboardEntries = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val clipScroll = ScrollView(this)
        clipScroll.addView(clipboardEntries)
        val clipScrollParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(150)
        )
        clipScrollParams.setMargins(0, dp(6), 0, 0)
        clipScroll.layoutParams = clipScrollParams
        clipboardBox?.addView(clipScroll)

        keysBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(4)
            setPadding(p, p, p, p)
        }

        // Key-press preview floats above the top row. It is not clickable,
        // so touches fall through to the keys underneath it.
        keyPreview = TextView(this).apply {
            textSize = 34f
            setTextColor(Color.parseColor("#10222E"))
            setBackgroundResource(R.drawable.bg_card)
            setPadding(dp(16), dp(4), dp(16), dp(4))
            elevation = dp(4).toFloat()
            isClickable = false
            isFocusable = false
            visibility = View.GONE
        }
        val keyPreviewParams = FrameLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        )
        keyPreviewParams.setMargins(0, dp(2), 0, 0)
        keyPreview?.layoutParams = keyPreviewParams

        keysFrame = FrameLayout(this)
        keysFrame.addView(keysBox)
        keyPreview?.let { keysFrame.addView(it) }

        root.addView(toolbar)
        root.addView(suggestionBox)
        clipboardBox?.let { root.addView(it) }
        root.addView(keysFrame)
        applyTheme()
        buildKeys()
        return root
    }

    private fun toolbarButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            isAllCaps = false
            text = label
            textSize = 13f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            minimumWidth = 0
            minimumHeight = 0
            setPadding(dp(6), 0, dp(6), 0)
            setOnClickListener { onClick() }
        }
    }

    /** Small fixed-width button used in the suggestion strip (clipboard / cursor keys). */
    private fun stripButton(label: String, description: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            isAllCaps = false
            text = label
            contentDescription = description
            textSize = 15f
            setTextColor(Color.parseColor("#33505F"))
            setBackgroundResource(R.drawable.bg_key_action)
            minimumWidth = 0
            minimumHeight = 0
            setPadding(dp(2), 0, dp(2), 0)
            setOnClickListener { onClick() }
        }.also { button ->
            val params = LinearLayout.LayoutParams(dp(42), dp(36))
            params.setMargins(dp(2), 0, dp(2), 0)
            button.layoutParams = params
            stripButtons.add(button)
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        updateEnterLabel(info)
        refreshKeyboardPrefs()
        applyTheme()
        clipboardBox?.visibility = View.GONE
        if (::keysBox.isInitialized) buildKeys()
    }

    override fun onFinishInput() {
        // Keyboard hidden mid-dictation: finish and commit what we have.
        // Either way, free the resident pack shortly after (a dictation
        // final re-schedules with an idle delay).
        if (dictating) session?.stop() else scheduleSessionUnload(10_000)
        super.onFinishInput()
    }

    override fun onDestroy() {
        stopRepeat()
        cancelSessionUnload()
        session?.release()
        session = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ key layouts

    private fun textKeys(labels: List<String>): List<KeyDef> =
        labels.map { KeyDef(it, text = it) }

    /** Label for the cycle key: the layout it will switch TO next. */
    private fun nextLangLabel(current: KbMode): String = when (current) {
        KbMode.BANGLA -> "EN"
        KbMode.ENGLISH -> "DE"
        KbMode.GERMAN -> "বাংলা"
        else -> "বাংলা"
    }

    private fun rowsFor(current: KbMode): List<List<KeyDef>> {
        return when (current) {
            KbMode.ENGLISH -> {
                fun letter(c: Char): KeyDef {
                    val label = if (shift) c.uppercaseChar().toString() else c.toString()
                    return KeyDef(label, text = label)
                }
                listOf(
                    textKeys("1234567890".map { it.toString() }),
                    "qwertyuiop".map { letter(it) },
                    listOf(KeyDef("⇧", action = KbAction.SHIFT, weight = 1.4f, actionKey = true)) +
                        "asdfghjkl".map { letter(it) } +
                        listOf(KeyDef("⌫", action = KbAction.BACKSPACE, weight = 1.4f, actionKey = true)),
                    listOf(KeyDef("বাংলা", action = KbAction.MODE_BN, weight = 1.4f, actionKey = true)) +
                        "zxcvbnm".map { letter(it) } +
                        listOf(KeyDef(enterLabel, action = KbAction.ENTER, weight = 1.4f, actionKey = true)),
                    listOf(
                        KeyDef(nextLangLabel(current), action = KbAction.MODE_CYCLE, weight = 1.1f, actionKey = true),
                        KeyDef(",", text = ","),
                        KeyDef("Space", action = KbAction.SPACE, weight = 3.6f),
                        KeyDef(".", text = "."),
                        KeyDef("?123", action = KbAction.MODE_SYM, weight = 1.3f, actionKey = true)
                    )
                )
            }
            KbMode.BANGLA -> listOf(
                textKeys(listOf("অ", "আ", "ই", "ঈ", "উ", "ঊ", "ঋ", "এ", "ঐ", "ও", "ঔ")),
                textKeys(listOf("ক", "খ", "গ", "ঘ", "ঙ", "চ", "ছ", "জ", "ঝ", "ঞ")),
                textKeys(listOf("ট", "ঠ", "ড", "ঢ", "ণ", "ত", "থ", "দ", "ধ", "ন")),
                textKeys(listOf("প", "ফ", "ব", "ভ", "ম", "য", "র", "ল", "শ", "ষ", "স", "হ")),
                textKeys(listOf("া", "ি", "ী", "ু", "ূ", "ৃ", "ে", "ৈ", "ো", "ৌ", "্")),
                textKeys(listOf("য়", "ড়", "ঢ়", "ৎ", "ং", "ঃ", "ঁ", "৳")),
                listOf(
                    KeyDef(nextLangLabel(current), action = KbAction.MODE_CYCLE, weight = 1.2f, actionKey = true),
                    KeyDef("স্পেস", action = KbAction.SPACE, weight = 3.2f),
                    KeyDef("।", text = "।"),
                    KeyDef("⌫", action = KbAction.BACKSPACE, weight = 1.2f, actionKey = true),
                    KeyDef(enterLabel, action = KbAction.ENTER, weight = 1.2f, actionKey = true)
                )
            )
            KbMode.SYMBOLS -> listOf(
                textKeys("1234567890".map { it.toString() }),
                textKeys(listOf("০", "১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯")),
                textKeys(listOf("-", "/", ":", ";", "(", ")", "$", "&", "@", "\"")),
                textKeys(listOf(".", ",", "?", "!", "'", "#", "%", "*", "+", "=")),
                listOf(
                    KeyDef("বাংলা", action = KbAction.MODE_CYCLE, weight = 1.2f, actionKey = true),
                    KeyDef("ABC", action = KbAction.MODE_EN, weight = 1f, actionKey = true),
                    KeyDef("Space", action = KbAction.SPACE, weight = 3f),
                    KeyDef("⌫", action = KbAction.BACKSPACE, weight = 1.2f, actionKey = true),
                    KeyDef(enterLabel, action = KbAction.ENTER, weight = 1.2f, actionKey = true)
                )
            )
            KbMode.GERMAN -> {
                fun letter(c: Char): KeyDef {
                    val label = when {
                        shift && c == 'ß' -> "SS"
                        shift -> c.uppercaseChar().toString()
                        else -> c.toString()
                    }
                    return KeyDef(label, text = label)
                }
                listOf(
                    textKeys("1234567890".map { it.toString() }),
                    "qwertzuiopü".map { letter(it) },
                    listOf(KeyDef("⇧", action = KbAction.SHIFT, weight = 1.3f, actionKey = true)) +
                        "asdfghjklöä".map { letter(it) } +
                        listOf(KeyDef("⌫", action = KbAction.BACKSPACE, weight = 1.3f, actionKey = true)),
                    "yxcvbnm".map { letter(it) } +
                        listOf(
                            KeyDef(if (shift) "SS" else "ß", text = if (shift) "SS" else "ß"),
                            KeyDef(",", text = ","),
                            KeyDef(".", text = ".")
                        ),
                    listOf(
                        KeyDef(nextLangLabel(current), action = KbAction.MODE_CYCLE, weight = 1.3f, actionKey = true),
                        KeyDef("?123", action = KbAction.MODE_SYM, weight = 1.1f, actionKey = true),
                        KeyDef("Space", action = KbAction.SPACE, weight = 2.8f),
                        KeyDef(enterLabel, action = KbAction.ENTER, weight = 1.3f, actionKey = true),
                        KeyDef("⌄", action = KbAction.HIDE, weight = 1f, actionKey = true)
                    )
                )
            }
            KbMode.EMOJI -> {
                val emojis = when (emojiCategory) {
                    1 -> listOf("🍎", "🍌", "🍇", "🍓", "🍔", "🍕", "🍟", "🌮", "🍩", "🍦", "🍰", "🍫", "☕", "🍵", "🍿", "🍪", "🍊", "🍋", "🍉", "🍒", "🥑", "🧀", "🍞", "🥤")
                    2 -> listOf("📱", "💻", "⌚", "📷", "🎧", "🚗", "🚀", "✈️", "🚲", "⚽", "🏀", "🎸", "🎮", "📚", "✏️", "💡", "🔑", "💎", "🎁", "🎈", "⭐", "🌙", "☀️", "🌈")
                    3 -> recentEmojis().ifEmpty {
                        listOf("😀", "😁", "😂", "🤣", "😊", "😍", "😘", "😎", "😐", "🙁", "😢", "😭", "😡", "🥺", "👍", "🙏", "❤️", "💔", "💯", "🔥", "✨", "🎉", "⭐", "👀")
                    }
                    else -> listOf("😀", "😁", "😂", "🤣", "😊", "😍", "😘", "😎", "😐", "🙁", "😢", "😭", "😡", "🥺", "👍", "👏", "🙏", "❤️", "💔", "💯", "🔥", "✨", "🎉", "⭐")
                }
                emojis.chunked(8).map { textKeys(it) } + listOf(
                    listOf(
                        KeyDef("বাংলা", action = KbAction.MODE_CYCLE, weight = 1.2f, actionKey = true),
                        KeyDef("ABC", action = KbAction.MODE_EN, weight = 1f, actionKey = true),
                        KeyDef("Space", action = KbAction.SPACE, weight = 3f),
                        KeyDef("⌫", action = KbAction.BACKSPACE, weight = 1.2f, actionKey = true),
                        KeyDef(enterLabel, action = KbAction.ENTER, weight = 1.2f, actionKey = true)
                    )
                )
            }
        }
    }

    private fun buildKeys() {
        keysBox.removeAllViews()
        if (mode == KbMode.EMOJI) {
            val tabRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val tabs = listOf(
                Triple("😀", "Faces", KbAction.EMOJI_FACES),
                Triple("🍔", "Food", KbAction.EMOJI_FOOD),
                Triple("🚀", "Things", KbAction.EMOJI_THINGS),
                Triple("🕐", "Frequent", KbAction.EMOJI_FREQUENT)
            )
            var tabIndex = 0
            for ((emoji, name, action) in tabs) {
                val selected = emojiCategory == tabIndex
                val tab = Button(this).apply {
                    isAllCaps = false
                    text = "$emoji $name"
                    contentDescription = name
                    textSize = 13f
                    setTextColor(
                        if (selected) Color.WHITE
                        else if (themeDark) Color.parseColor("#B9CBD6")
                        else Color.parseColor("#33505F")
                    )
                    setBackgroundResource(
                        when {
                            selected -> R.drawable.bg_primary_button
                            themeDark -> R.drawable.bg_key_dark_action
                            else -> R.drawable.bg_key_action
                        }
                    )
                    minimumWidth = 0
                    minimumHeight = 0
                    setPadding(dp(2), 0, dp(2), 0)
                    includeFontPadding = false
                    setOnClickListener { onKey(KeyDef(name, action = action)) }
                }
                val params = LinearLayout.LayoutParams(0, dp(40), 1f)
                params.setMargins(dp(2), dp(3), dp(2), dp(3))
                tab.layoutParams = params
                tabRow.addView(tab)
                tabIndex++
            }
            keysBox.addView(tabRow)
        }
        for (row in rowsFor(mode)) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (def in row) {
                val button = Button(this).apply {
                    isAllCaps = false
                    text = def.label
                    textSize = when (mode) {
                        KbMode.EMOJI -> 23f
                        KbMode.BANGLA -> 19f
                        else -> 17f
                    }
                    val keyColor = if (themeDark) Color.parseColor("#E6EEF2") else Color.parseColor("#10222E")
                    val actionColor = if (themeDark) Color.parseColor("#B9CBD6") else Color.parseColor("#33505F")
                    var color = if (def.actionKey) actionColor else keyColor
                    if (def.action == KbAction.SHIFT && shift) color = Color.parseColor("#2FBFA5")
                    setTextColor(color)
                    setBackgroundResource(
                        when {
                            def.actionKey && themeDark -> R.drawable.bg_key_dark_action
                            def.actionKey -> R.drawable.bg_key_action
                            themeDark -> R.drawable.bg_key_dark
                            else -> R.drawable.bg_key
                        }
                    )
                    elevation = dp(1).toFloat()
                    setPadding(dp(1), 0, dp(1), 0)
                    minimumWidth = 0
                    minimumHeight = 0
                    includeFontPadding = false
                }
                val params = LinearLayout.LayoutParams(0, dp(50), def.weight)
                params.setMargins(dp(2), dp(3), dp(2), dp(3))
                button.layoutParams = params
                if (def.action == KbAction.BACKSPACE) {
                    setupBackspace(button)
                } else {
                    button.setOnClickListener { onKey(def) }
                    button.setOnTouchListener { view, event ->
                        when (event.action) {
                            MotionEvent.ACTION_DOWN -> {
                                if (prefsHaptics) {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                }
                                if (prefsPreview) {
                                    def.text?.let { showKeyPreview(it, view) }
                                }
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> hideKeyPreview()
                        }
                        false
                    }
                    if (def.action == KbAction.SPACE) {
                        button.setOnLongClickListener {
                            if (prefsHaptics) button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            toggleLayoutFromSpace()
                            true
                        }
                    }
                }
                rowLayout.addView(button)
            }
            keysBox.addView(rowLayout)
        }
        when (mode) {
            KbMode.BANGLA -> voiceLang = Lang.BN
            KbMode.ENGLISH -> voiceLang = Lang.EN
            KbMode.GERMAN -> voiceLang = Lang.DE
            else -> Unit
        }
        updateSuggestions()
    }

    private fun onKey(def: KeyDef) {
        when (def.action) {
            KbAction.SHIFT -> {
                shift = !shift
                buildKeys()
            }
            KbAction.MODE_CYCLE -> {
                mode = when (mode) {
                    KbMode.BANGLA -> KbMode.ENGLISH
                    KbMode.ENGLISH -> KbMode.GERMAN
                    KbMode.GERMAN -> KbMode.BANGLA
                    KbMode.SYMBOLS -> KbMode.BANGLA
                    KbMode.EMOJI -> KbMode.BANGLA
                }
                shift = false
                buildKeys()
            }
            KbAction.EMOJI_FACES -> {
                emojiCategory = 0
                buildKeys()
            }
            KbAction.EMOJI_FOOD -> {
                emojiCategory = 1
                buildKeys()
            }
            KbAction.EMOJI_THINGS -> {
                emojiCategory = 2
                buildKeys()
            }
            KbAction.EMOJI_FREQUENT -> {
                emojiCategory = 3
                buildKeys()
            }
            KbAction.MODE_EN -> {
                mode = KbMode.ENGLISH
                shift = false
                buildKeys()
            }
            KbAction.MODE_BN -> {
                mode = KbMode.BANGLA
                buildKeys()
            }
            KbAction.MODE_SYM -> {
                mode = KbMode.SYMBOLS
                buildKeys()
            }
            KbAction.BACKSPACE -> deleteBack()
            KbAction.SPACE -> {
                maybeAutocorrectBeforeSpace()
                commitText(" ")
            }
            KbAction.ENTER -> sendEnter()
            KbAction.HIDE -> hideWindow()
            null -> {
                if (mode == KbMode.EMOJI) def.text?.let { recordEmoji(it) }
                commitText(def.text.orEmpty())
                if ((mode == KbMode.ENGLISH || mode == KbMode.GERMAN) && shift) {
                    shift = false
                    buildKeys()
                }
            }
        }
    }

    private fun toggleEmoji() {
        if (mode == KbMode.EMOJI) {
            mode = modeBeforeEmoji
        } else {
            modeBeforeEmoji = mode
            mode = KbMode.EMOJI
        }
        buildKeys()
    }

    /** Long-press Space: quick Bangla <-> English toggle (symbols/emoji -> Bangla). */
    private fun toggleLayoutFromSpace() {
        mode = when (mode) {
            KbMode.BANGLA -> KbMode.ENGLISH
            KbMode.ENGLISH -> KbMode.GERMAN
            KbMode.GERMAN -> KbMode.BANGLA
            KbMode.SYMBOLS -> KbMode.BANGLA
            KbMode.EMOJI -> KbMode.BANGLA
        }
        buildKeys()
    }

    /** Enter key label follows the focused editor's declared action. */
    private fun updateEnterLabel(info: EditorInfo?) {
        enterLabel = info?.actionLabel?.toString()?.takeIf { it.isNotBlank() } ?: when (
            info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
        ) {
            EditorInfo.IME_ACTION_SEND -> "Send"
            EditorInfo.IME_ACTION_SEARCH -> "Search"
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_DONE -> "Done"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_PREVIOUS -> "Prev"
            else -> "⏎"
        }
    }

    /** Light/dark surfaces follow the system mode (applied on each input start). */
    private fun applyTheme() {
        themeDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        rootView?.setBackgroundColor(Color.parseColor(if (themeDark) "#14181B" else "#ECEFF1"))
        toolbarView?.setBackgroundColor(Color.parseColor(if (themeDark) "#0A4A3E" else "#0E7C66"))
        val stripColor = Color.parseColor(if (themeDark) "#1C2126" else "#F7FAFB")
        suggestionBoxView?.setBackgroundColor(stripColor)
        clipboardBox?.setBackgroundColor(stripColor)
        stripButtons.forEach { button ->
            button.setBackgroundResource(
                if (themeDark) R.drawable.bg_key_dark_action else R.drawable.bg_key_action
            )
            button.setTextColor(Color.parseColor(if (themeDark) "#B9CBD6" else "#33505F"))
        }
        suggestionButtons.forEach { button ->
            button.setTextColor(Color.parseColor(if (themeDark) "#E6EEF2" else "#10222E"))
        }
        keyPreview?.apply {
            setBackgroundResource(if (themeDark) R.drawable.bg_key_dark else R.drawable.bg_card)
            setTextColor(Color.parseColor(if (themeDark) "#E6EEF2" else "#10222E"))
        }
        if (::previewText.isInitialized) {
            previewText.setTextColor(Color.WHITE)
            previewText.setHintTextColor(
                Color.parseColor(if (themeDark) "#9FD8C6" else "#BFE3D8")
            )
        }
    }

    /**
     * Key-press bubble anchored above the pressed key (below it for the
     * top row), clamped to the keyboard width.
     */
    private fun showKeyPreview(text: String, anchor: View) {
        val preview = keyPreview ?: return
        if (text.isBlank() || !::keysFrame.isInitialized) return
        preview.text = text
        preview.visibility = View.VISIBLE
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        preview.measure(spec, spec)
        val anchorLoc = IntArray(2)
        anchor.getLocationOnScreen(anchorLoc)
        val frameLoc = IntArray(2)
        keysFrame.getLocationOnScreen(frameLoc)
        val x = anchorLoc[0] - frameLoc[0]
        val y = anchorLoc[1] - frameLoc[1]
        var left = x + anchor.width / 2 - preview.measuredWidth / 2
        val maxLeft = (keysFrame.width - preview.measuredWidth - dp(4)).coerceAtLeast(dp(4))
        left = left.coerceIn(dp(4), maxLeft)
        var top = y - preview.measuredHeight - dp(6)
        if (top < dp(2)) top = y + anchor.height + dp(6)
        val params = preview.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        params.gravity = Gravity.TOP or Gravity.START
        params.leftMargin = left
        params.topMargin = top
        preview.layoutParams = params
    }

    private fun hideKeyPreview() {
        keyPreview?.visibility = View.GONE
    }

    // ------------------------------------------------------------ emoji recents

    private fun emojiPrefs() = getSharedPreferences("ltsebd_emoji", MODE_PRIVATE)

    private fun recordEmoji(emoji: String) {
        try {
            val raw = emojiPrefs().getString("counts", null)
            val counts = if (raw.isNullOrBlank()) JSONObject() else JSONObject(raw)
            counts.put(emoji, counts.optInt(emoji, 0) + 1)
            emojiPrefs().edit().putString("counts", counts.toString()).apply()
        } catch (t: Throwable) {
            // Recents are best-effort only.
        }
    }

    private fun recentEmojis(): List<String> {
        return try {
            val raw = emojiPrefs().getString("counts", null) ?: return emptyList()
            if (raw.isBlank()) return emptyList()
            val counts = JSONObject(raw)
            val scored = mutableListOf<Pair<String, Int>>()
            val iter = counts.keys()
            while (iter.hasNext()) {
                val key = iter.next()
                scored.add(key to counts.optInt(key, 0))
            }
            scored.sortedByDescending { it.second }.take(24).map { it.first }
        } catch (t: Throwable) {
            emptyList()
        }
    }

    private fun commitText(text: String) {
        if (text.isEmpty()) return
        val ic = currentInputConnection ?: return
        if (composingActive) {
            runCatching { ic.finishComposingText() }
            composingActive = false
        }
        ic.commitText(text, 1)
        updateSuggestions()
    }

    private fun deleteBack() {
        val ic = currentInputConnection ?: return
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        updateSuggestions()
    }

    private fun sendEnter() {
        val ic = currentInputConnection ?: return
        if (composingActive) {
            runCatching { ic.finishComposingText() }
            composingActive = false
        }
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        updateSuggestions()
    }

    private fun setupBackspace(button: Button) {
        button.setOnClickListener { deleteBack() }
        button.setOnLongClickListener {
            deleteBack()
            startRepeat()
            true
        }
        button.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                stopRepeat()
                hideKeyPreview()
            }
            false
        }
    }

    private fun startRepeat() {
        stopRepeat()
        val runnable = object : Runnable {
            override fun run() {
                deleteBack()
                repeatHandler.postDelayed(this, 80)
            }
        }
        repeatRunnable = runnable
        repeatHandler.postDelayed(runnable, 420)
    }

    private fun stopRepeat() {
        repeatRunnable?.let { repeatHandler.removeCallbacks(it) }
        repeatRunnable = null
    }

    // ------------------------------------------------ suggestions & cursor

    private fun refreshKeyboardPrefs() {
        prefsSuggestions = KeyboardPrefs.suggestions(this)
        prefsAutocorrect = KeyboardPrefs.autocorrect(this)
        prefsPreview = KeyboardPrefs.keyPreview(this)
        prefsHaptics = KeyboardPrefs.haptics(this)
    }

    /** Word immediately before the cursor (after the last space/punctuation), or "". */
    private fun currentWordBeforeCursor(): String {
        val ic = currentInputConnection ?: return ""
        val before = runCatching { ic.getTextBeforeCursor(64, 0)?.toString() }.getOrNull()
            ?: return ""
        val idx = before.indexOfLast {
            it.isWhitespace() || it in "।.,!?;:()[]{}<>«»“”‘’/|-–—"
        }
        return if (idx >= 0) before.substring(idx + 1) else before
    }

    // ------------------------------------------------------------ strip undo

    private fun setUndo(word: String, replacement: String) {
        undoWord = word
        undoReplacement = replacement
        updateUndoButton()
    }

    private fun clearUndo() {
        undoWord = null
        undoReplacement = null
        updateUndoButton()
    }

    private fun updateUndoButton() {
        undoButton?.visibility = if (undoWord != null) View.VISIBLE else View.INVISIBLE
    }

    /** Reverses the last autocorrect/suggestion replacement (keeping a typed trailing space). */
    private fun performUndo() {
        val word = undoWord
        val replacement = undoReplacement
        clearUndo()
        if (word == null || replacement.isNullOrEmpty()) return
        val ic = currentInputConnection ?: return
        val before = runCatching { ic.getTextBeforeCursor(64, 0)?.toString() }.getOrNull()
            ?: return
        val hasTrailingSpace = before.endsWith(" ")
        val core = if (hasTrailingSpace) before.dropLast(1) else before
        if (!core.endsWith(replacement)) return
        val deleteCount = replacement.length + if (hasTrailingSpace) 1 else 0
        ic.deleteSurroundingText(deleteCount, 0)
        val restore = if (hasTrailingSpace) "$word " else word
        if (restore.isNotEmpty()) ic.commitText(restore, 1)
        updateSuggestions()
    }

    private fun updateSuggestions() {
        if (suggestionButtons.isEmpty()) return
        val lang: Lang? = when (mode) {
            KbMode.BANGLA -> Lang.BN
            KbMode.ENGLISH -> Lang.EN
            KbMode.GERMAN -> Lang.DE
            else -> null
        }
        val usable = prefsSuggestions && lang != null && !composingActive && !dictating
        currentSuggestions = if (usable && lang != null) {
            SuggestionEngine.suggest(currentWordBeforeCursor(), lang, suggestionButtons.size)
        } else {
            emptyList()
        }
        suggestionButtons.forEachIndexed { index, button ->
            val candidate = currentSuggestions.getOrNull(index)
            button.text = candidate.orEmpty()
            button.visibility = if (candidate.isNullOrEmpty()) View.INVISIBLE else View.VISIBLE
        }
    }

    /** Tap a suggestion: delete the current word and commit the candidate in its place. */
    private fun applySuggestionAt(index: Int) {
        val suggestion = currentSuggestions.getOrNull(index) ?: return
        val ic = currentInputConnection ?: return
        if (composingActive) {
            runCatching { ic.finishComposingText() }
            composingActive = false
        }
        val word = currentWordBeforeCursor()
        setUndo(word, suggestion)
        if (word.isNotEmpty()) ic.deleteSurroundingText(word.length, 0)
        ic.commitText(suggestion, 1)
        updateSuggestions()
    }

    /**
     * On Space: replace a one-edit typo (length >= 4, not itself a known
     * word) with its closest dictionary neighbour, then let the caller
     * commit the space. No-op when autocorrect is off / dictating.
     */
    private fun maybeAutocorrectBeforeSpace() {
        if (!prefsAutocorrect || composingActive || dictating) return
        val lang: Lang = when (mode) {
            KbMode.BANGLA -> Lang.BN
            KbMode.ENGLISH -> Lang.EN
            KbMode.GERMAN -> Lang.DE
            else -> return
        }
        val word = currentWordBeforeCursor()
        if (word.length < 4) return
        if (SuggestionEngine.contains(word, lang)) return
        val best = SuggestionEngine.fuzzyBest(word, lang) ?: return
        val ic = currentInputConnection ?: return
        setUndo(word, best)
        ic.deleteSurroundingText(word.length, 0)
        ic.commitText(best, 1)
    }

    private fun moveCursorLeft() = moveCursor(KeyEvent.KEYCODE_DPAD_LEFT)

    private fun moveCursorRight() = moveCursor(KeyEvent.KEYCODE_DPAD_RIGHT)

    private fun moveCursor(keyCode: Int) {
        val ic = currentInputConnection ?: return
        if (composingActive) {
            runCatching { ic.finishComposingText() }
            composingActive = false
        }
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        updateSuggestions()
    }

    // ------------------------------------------------------- clipboard panel

    private fun toggleClipboardPanel() {
        val box = clipboardBox ?: return
        if (box.visibility == View.VISIBLE) {
            box.visibility = View.GONE
        } else {
            ClipboardHistory.purgeOlderThan(this, KeyboardPrefs.clipRetentionDays(this))
            // The IME is foreground right now, so it may read the clipboard.
            ClipboardHistory.addCurrentClipboard(this)
            rebuildClipboardPanel()
            box.visibility = View.VISIBLE
        }
    }

    private fun rebuildClipboardPanel() {
        val entries = clipboardEntries ?: return
        entries.removeAllViews()
        val items = ClipboardHistory.load(this)
        if (items.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Nothing copied yet — copy text in any app, or use Copy in LtsEBD."
                textSize = 14f
                setTextColor(Color.parseColor("#5E7280"))
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
            entries.addView(empty)
            return
        }
        for (item in items) {
            val row = Button(this).apply {
                isAllCaps = false
                text = item
                textSize = 15f
                setTextColor(Color.parseColor(if (themeDark) "#E6EEF2" else "#10222E"))
                setBackgroundResource(if (themeDark) R.drawable.bg_key_dark else R.drawable.bg_key)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener {
                    commitText(item)
                    clipboardBox?.visibility = View.GONE
                }
                setOnLongClickListener {
                    ClipboardHistory.remove(this@VoiceKeyboardService, item)
                    rebuildClipboardPanel()
                    true
                }
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            params.setMargins(0, 0, 0, dp(6))
            row.layoutParams = params
            entries.addView(row)
        }
    }

    // ------------------------------------------------------------ voice input

    private fun toggleMic() {
        if (dictating) {
            session?.stop()
        } else {
            startDictation()
        }
    }

    private fun cancelSessionUnload() {
        unloadRunnable?.let { mainHandler.removeCallbacks(it) }
        unloadRunnable = null
    }

    /** Free the resident pack after an idle spell; the next dictation reloads it. */
    private fun scheduleSessionUnload(delayMs: Long = 45_000) {
        cancelSessionUnload()
        if (session == null) return
        val runnable = Runnable {
            unloadRunnable = null
            if (!dictating) session?.unloadModels()
        }
        unloadRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun startDictation() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(
                this,
                "Grant microphone permission in the LtsEBD app first",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(intent)
            return
        }

        cancelSessionUnload()
        dictating = true
        setMicUi(recording = true)
        if (::previewText.isInitialized) previewText.text = "মডেল তৈরি হচ্ছে…"
        updateSuggestions()

        // The session object (and its loaded pack) is reused across
        // dictations: VoiceSession caches the pack per language and only
        // frees it on unloadModels()/release() (idle timer above / destroy).
        val engine = session ?: VoiceSession(applicationContext, object : VoiceSession.Callback {
            override fun onReady(lang: Lang) {
                mainHandler.post {
                    setMicUi(recording = true)
                    previewText.text = when (lang) {
                        Lang.BN -> "শুনছি… বলুন"
                        Lang.EN -> "Listening… speak now"
                        Lang.DE -> "Ich höre zu… sprich jetzt"
                    }
                }
            }

            override fun onPartial(text: String) {
                mainHandler.post {
                    previewText.text = text
                    currentInputConnection?.setComposingText(text, 1)
                    composingActive = text.isNotEmpty()
                    updateSuggestions()
                }
            }

            override fun onFinal(text: String, lang: Lang) {
                mainHandler.post {
                    dictating = false
                    setMicUi(recording = false)
                    val ic = currentInputConnection
                    if (text.isNotBlank()) {
                        if (ic != null) {
                            if (composingActive) {
                                runCatching { ic.finishComposingText() }
                                composingActive = false
                            }
                            ic.commitText(text, 1)
                        }
                        previewText.text = text
                    } else {
                        runCatching { ic?.finishComposingText() }
                        composingActive = false
                        previewText.text = "কিছু শোনা যায়নি"
                    }
                    clearUndo()
                    updateSuggestions()
                    scheduleSessionUnload()
                }
            }

            override fun onError(message: String) {
                mainHandler.post {
                    dictating = false
                    setMicUi(recording = false)
                    previewText.text = message
                    updateSuggestions()
                    scheduleSessionUnload()
                }
            }

            override fun onStopped() {
                mainHandler.post {
                    dictating = false
                    setMicUi(recording = false)
                    updateSuggestions()
                    scheduleSessionUnload()
                }
            }
        }).also { session = it }

        engine.start(voiceLang)
    }
    private fun setMicUi(recording: Boolean) {
        micButton?.apply {
            text = if (recording) "⏹" else "🎤"
            setBackgroundResource(
                if (recording) R.drawable.bg_stop_button else R.drawable.bg_chip
            )
        }
    }

    // ------------------------------------------------------------ toolbar tools

    private fun launchOverlay() {
        if (Settings.canDrawOverlays(this)) {
            try {
                startService(Intent(this, FloatingMicService::class.java))
                Toast.makeText(this, "Floating mic on — drag 🎤 anywhere", Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                Toast.makeText(this, "Could not start floating mic: ${t.message}", Toast.LENGTH_LONG).show()
                openMain()
            }
        } else {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { startActivity(intent) }.onFailure { openMain() }
        }
    }

    private fun showImePicker() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showInputMethodPicker()
    }

    private fun openMain() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        runCatching { startActivity(intent) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
