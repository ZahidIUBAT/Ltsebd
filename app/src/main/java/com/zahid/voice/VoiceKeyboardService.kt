package com.zahid.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
import android.widget.TextView
import android.widget.Toast
import android.inputmethodservice.InputMethodService

/**
 * LtsEBD keyboard: a full Bangla-first IME with voice typing anywhere.
 *
 *  - Toolbar: mic toggle (voice dictation, live partials shown as composing
 *    text + in the preview strip), floating-mic overlay launch, keyboard
 *    switcher and hide.
 *  - Layouts: BANGLA (vowels / consonants / matras + virama, so conjuncts
 *    like ক্ষ are typed as sequences; extra row: য় ড় ৎ ং ঃ ঁ ৳), ENGLISH
 *    (QWERTY + shift + numbers), SYMBOLS (incl. Bengali numerals ০-৯),
 *    EMOJI. Bottom-left keys switch layouts; long-press Space toggles
 *    Bangla/English. The Enter key shows the focused editor's action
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

    private enum class KbMode { BANGLA, ENGLISH, SYMBOLS, EMOJI }

    private enum class KbAction { SHIFT, BACKSPACE, SPACE, ENTER, MODE_EN, MODE_BN, MODE_SYM, HIDE }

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

    // ------------------------------------------------------------ view setup

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#ECEFF1"))
        }

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0E7C66"))
            val p = dp(6)
            setPadding(p, p, p, p)
        }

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
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        )
        keyPreviewParams.setMargins(0, dp(2), 0, 0)
        keyPreview?.layoutParams = keyPreviewParams

        val keysFrame = FrameLayout(this)
        keysFrame.addView(keysBox)
        keyPreview?.let { keysFrame.addView(it) }

        root.addView(toolbar)
        root.addView(keysFrame)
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

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        updateEnterLabel(info)
        if (::keysBox.isInitialized) buildKeys()
    }

    override fun onFinishInput() {
        // Keyboard hidden mid-dictation: finish and commit what we have.
        session?.stop()
        super.onFinishInput()
    }

    override fun onDestroy() {
        stopRepeat()
        session?.release()
        session = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ key layouts

    private fun textKeys(labels: List<String>): List<KeyDef> =
        labels.map { KeyDef(it, text = it) }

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
                        KeyDef("?123", action = KbAction.MODE_SYM, weight = 1.3f, actionKey = true),
                        KeyDef(",", text = ","),
                        KeyDef("Space", action = KbAction.SPACE, weight = 4f),
                        KeyDef(".", text = "."),
                        KeyDef("⌄", action = KbAction.HIDE, weight = 1.2f, actionKey = true)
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
                    KeyDef("ENG", action = KbAction.MODE_EN, weight = 1.2f, actionKey = true),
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
                    KeyDef("বাংলা", action = KbAction.MODE_BN, weight = 1.2f, actionKey = true),
                    KeyDef("ABC", action = KbAction.MODE_EN, weight = 1f, actionKey = true),
                    KeyDef("Space", action = KbAction.SPACE, weight = 3f),
                    KeyDef("⌫", action = KbAction.BACKSPACE, weight = 1.2f, actionKey = true),
                    KeyDef(enterLabel, action = KbAction.ENTER, weight = 1.2f, actionKey = true)
                )
            )
            KbMode.EMOJI -> listOf(
                textKeys(listOf("😀", "😁", "😂", "🤣", "😊", "😍", "😘", "😎")),
                textKeys(listOf("😐", "🙁", "😢", "😭", "😡", "🥺", "👍", "🙏")),
                textKeys(listOf("❤️", "💔", "💯", "🔥", "✨", "🎉", "⭐", "👀")),
                textKeys(listOf("🚀", "🌙", "☀️", "🌈", "🍎", "🍔", "⚽", "📱")),
                listOf(
                    KeyDef("বাংলা", action = KbAction.MODE_BN, weight = 1.2f, actionKey = true),
                    KeyDef("ABC", action = KbAction.MODE_EN, weight = 1f, actionKey = true),
                    KeyDef("Space", action = KbAction.SPACE, weight = 3f),
                    KeyDef("⌫", action = KbAction.BACKSPACE, weight = 1.2f, actionKey = true),
                    KeyDef(enterLabel, action = KbAction.ENTER, weight = 1.2f, actionKey = true)
                )
            )
        }
    }

    private fun buildKeys() {
        keysBox.removeAllViews()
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
                    var color = if (def.actionKey) Color.parseColor("#33505F") else Color.parseColor("#10222E")
                    if (def.action == KbAction.SHIFT && shift) color = Color.parseColor("#0E7C66")
                    setTextColor(color)
                    setBackgroundResource(if (def.actionKey) R.drawable.bg_key_action else R.drawable.bg_key)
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
                                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                def.text?.let { showKeyPreview(it) }
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> hideKeyPreview()
                        }
                        false
                    }
                    if (def.action == KbAction.SPACE) {
                        button.setOnLongClickListener {
                            button.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            toggleLayoutFromSpace()
                            true
                        }
                    }
                }
                rowLayout.addView(button)
            }
            keysBox.addView(rowLayout)
        }
    }

    private fun onKey(def: KeyDef) {
        when (def.action) {
            KbAction.SHIFT -> {
                shift = !shift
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
            KbAction.SPACE -> commitText(" ")
            KbAction.ENTER -> sendEnter()
            KbAction.HIDE -> hideWindow()
            null -> {
                commitText(def.text.orEmpty())
                if (mode == KbMode.ENGLISH && shift) {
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
            KbMode.ENGLISH -> KbMode.BANGLA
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

    private fun showKeyPreview(text: String) {
        val preview = keyPreview ?: return
        if (text.isBlank()) return
        preview.text = text
        preview.visibility = View.VISIBLE
    }

    private fun hideKeyPreview() {
        keyPreview?.visibility = View.GONE
    }

    private fun commitText(text: String) {
        if (text.isEmpty()) return
        val ic = currentInputConnection ?: return
        if (composingActive) {
            runCatching { ic.finishComposingText() }
            composingActive = false
        }
        ic.commitText(text, 1)
    }

    private fun deleteBack() {
        val ic = currentInputConnection ?: return
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
    }

    private fun sendEnter() {
        val ic = currentInputConnection ?: return
        if (composingActive) {
            runCatching { ic.finishComposingText() }
            composingActive = false
        }
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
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

    // ------------------------------------------------------------ voice input

    private fun toggleMic() {
        val current = session
        if (current != null) {
            // Stop (also covers the still-loading phase: the queued
            // start aborts and the final callback clears the session).
            current.stop()
        } else {
            startDictation()
        }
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

        // Holder so callbacks (which fire later, on the main thread) can
        // tell whether they still belong to the current session.
        var engineHolder: VoiceSession? = null
        val engine = VoiceSession(applicationContext, object : VoiceSession.Callback {
            override fun onReady(lang: Lang) {
                mainHandler.post {
                    setMicUi(recording = true)
                    previewText.text = "শুনছি… বলুন"
                }
            }

            override fun onPartial(text: String) {
                mainHandler.post {
                    previewText.text = text
                    currentInputConnection?.setComposingText(text, 1)
                    composingActive = text.isNotEmpty()
                }
            }

            override fun onFinal(text: String, lang: Lang) {
                mainHandler.post {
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
                    if (session === engineHolder) {
                        session = null
                        engineHolder?.release()
                        engineHolder = null
                    }
                }
            }

            override fun onError(message: String) {
                mainHandler.post {
                    setMicUi(recording = false)
                    previewText.text = message
                    if (session === engineHolder) {
                        session = null
                        engineHolder?.release()
                        engineHolder = null
                    }
                }
            }

            override fun onStopped() {
                mainHandler.post {
                    setMicUi(recording = false)
                    if (session === engineHolder) {
                        session = null
                        engineHolder?.release()
                        engineHolder = null
                    }
                }
            }
        })
        engineHolder = engine
        session = engine
        engine.start(Lang.BN)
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
