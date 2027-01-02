package com.zahid.voice

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * LtsEBD home screen (offline voice keyboard app):
 *  - standalone dictation in the selected language (বাংলা/English/Deutsch)
 *  - enable/switch-to the LtsEBD keyboard (voice typing anywhere)
 *  - floating mic overlay (draggable bubble → popup dictation → clipboard)
 *
 * The Bangla model pack is bundled in APK assets and unpacked on first
 * launch; the app has no INTERNET permission and works fully offline.
 * UI is built programmatically (no AndroidX dependency in this app).
 * Motion: the status dot pulses while dictating, a progress bar shows
 * while models prepare, and the mic button swaps icon/color between
 * Start (teal + mic) and Stop (red + stop) states.
 */
class MainActivity : Activity() {

    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var secondPassBox: CheckBox
    private lateinit var micButton: Button
    private lateinit var overlayButton: Button
    private lateinit var enableKeyboardButton: Button
    private lateinit var switchKeyboardButton: Button
    private lateinit var keyboardStatusDetail: TextView
    private var dictLang: Lang = Lang.BN
    private lateinit var langBnButton: Button
    private lateinit var langEnButton: Button
    private lateinit var langDeButton: Button
    private lateinit var transcript: EditText

    private var pulseSet: AnimatorSet? = null
    private var session: VoiceSession? = null
    private var overlayRunning = false

    @Volatile
    private var dictating = false

    /** Text that existed before dictation started; partials/finals append after it. */
    private var baseText = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dictLang = KeyboardPrefs.dictationLang(this)
        buildUi()
        prefetchModels()
    }

    override fun onResume() {
        super.onResume()
        updateOverlayButton()
        updateKeyboardStatus()
    }

    override fun onStop() {
        super.onStop()
        // Free the resident model pack while backgrounded; it reloads
        // from assets on the next dictation. Frees ~120 MB native heap.
        session?.unloadModels()
    }

    override fun onDestroy() {
        stopPulse()
        session?.release()
        session = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        val padding = dp(16)

        val title = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_hero)
            val p = dp(20)
            setPadding(p, p, p, p)
            addView(TextView(this@MainActivity).apply {
                text = "LtsEBD"
                textSize = 28f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
            })
            addView(TextView(this@MainActivity).apply {
                text = "বাংলা · English · Deutsch voice keyboard — 100% offline"
                textSize = 14f
                setTextColor(Color.parseColor("#D9F2E8"))
                setPadding(0, dp(4), 0, 0)
            })
        }

        statusDot = View(this).apply {
            setBackgroundResource(R.drawable.bg_dot)
        }
        val dotParams = LinearLayout.LayoutParams(dp(12), dp(12))
        dotParams.gravity = Gravity.CENTER_VERTICAL
        statusDot.layoutParams = dotParams

        statusText = TextView(this).apply {
            text = "Bangla · English · Deutsch voice typing, fully offline (models bundled). " +
                "On Xiaomi/HyperOS allow Autostart + Battery \"No restrictions\" for this app, " +
                "and \"Display over other apps\" for the floating mic."
            textSize = 14f
            setTextColor(Color.parseColor("#24404A"))
        }
        val statusTextParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        statusTextParams.setMargins(dp(10), 0, 0, 0)
        statusText.layoutParams = statusTextParams

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_status_pill)
            val p = dp(12)
            setPadding(p, dp(10), p, dp(10))
            addView(statusDot)
            addView(statusText)
        }
        val statusCardParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        statusCardParams.setMargins(0, dp(10), 0, 0)
        statusCard.layoutParams = statusCardParams

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
        }
        val progressParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        progressParams.setMargins(dp(4), dp(8), dp(4), 0)
        progressBar.layoutParams = progressParams

        micButton = Button(this).apply {
            isAllCaps = false
            textSize = 18f
            setTextColor(Color.WHITE)
            setOnClickListener { toggleMic() }
            elevation = dp(3).toFloat()
            compoundDrawablePadding = dp(10)
        }
        val micParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(58)
        )
        micParams.setMargins(0, dp(12), 0, 0)
        micButton.layoutParams = micParams

        secondPassBox = CheckBox(this).apply {
            text = "High-accuracy second pass (slower, uses more battery)"
            textSize = 14f
            isChecked = true
        }

        val speakCard = cardColumn()
        speakCard.addView(sectionLabel("DICTATION LANGUAGE"))
        val langRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        langBnButton = langChip("বাংলা") { setDictLang(Lang.BN) }
        langEnButton = langChip("English") { setDictLang(Lang.EN) }
        langDeButton = langChip("Deutsch") { setDictLang(Lang.DE) }
        langRow.addView(langBnButton)
        langRow.addView(langEnButton)
        langRow.addView(langDeButton)
        speakCard.addView(langRow)
        speakCard.addView(micButton)
        speakCard.addView(secondPassBox)
        speakCard.addView(hintText("Or switch to the LtsEBD keyboard in any app and tap its 🎤 — text goes straight into the field you are typing in. The keyboard mic follows its layout language."))

        enableKeyboardButton = menuButton("Enable LtsEBD keyboard") { openImeSettings() }
        switchKeyboardButton = menuButton("Choose input method") { showImePicker() }
        overlayButton = menuButton("Floating mic overlay: OFF") { toggleOverlay() }

        val keyboardCard = cardColumn()
        keyboardCard.addView(sectionLabel("KEYBOARD & FLOATING MIC"))
        keyboardCard.addView(enableKeyboardButton)
        keyboardCard.addView(switchKeyboardButton)
        keyboardStatusDetail = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#5E7280"))
            setPadding(0, dp(4), 0, dp(2))
        }
        keyboardCard.addView(keyboardStatusDetail)
        keyboardCard.addView(overlayButton)

        val keyboardSettingsButton = menuButton("Keyboard settings") {
            startActivity(Intent(this, ImeSettingsActivity::class.java))
        }
        keyboardCard.addView(keyboardSettingsButton)
        keyboardCard.addView(hintText("Floating mic: drag the 🎤 bubble over any app, tap it and speak Bangla — the text is copied so you can paste anywhere. Everything LtsEBD copies lands in the keyboard clipboard history (📋 key)."))

        transcript = EditText(this).apply {
            hint = "আপনার লেখা এখানে আসবে — কপি বা শেয়ার করার আগে এডিট করতে পারবেন।"
            gravity = Gravity.TOP
            minLines = 6
            textSize = 17f
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }

        val transcriptCard = cardColumn()
        transcriptCard.addView(sectionLabel("TRANSCRIPT"))
        transcriptCard.addView(transcript, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        val copyButton = actionButton("Copy") { copyTranscript() }
        val shareButton = actionButton("Share") { shareTranscript() }
        val clearButton = actionButton("Clear") {
            transcript.setText("")
            baseText = ""
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val actionsParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            actionsParams.setMargins(0, dp(10), 0, 0)
            layoutParams = actionsParams
            addView(copyButton)
            addView(shareButton)
            addView(clearButton)
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(title)
            addView(statusCard)
            addView(progressBar)
            addView(withTopMargin(speakCard, dp(12)))
            addView(withTopMargin(keyboardCard, dp(12)))
            addView(withTopMargin(transcriptCard, dp(12)))
            addView(actions)
        }

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#EEF3F5"))
            addView(column)
        }
        setContentView(scroll)
        setListeningUi(false)
        updateOverlayButton()
        updateKeyboardStatus()
        refreshLangChips()
    }

    private fun cardColumn(): LinearLayout {
        val p = dp(16)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card)
            setPadding(p, dp(12), p, dp(12))
            elevation = dp(1).toFloat()
        }
    }

    private fun withTopMargin(view: View, top: Int): View {
        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        params.setMargins(0, top, 0, 0)
        view.layoutParams = params
        return view
    }

    private fun sectionLabel(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#7A8A96"))
            setPadding(0, 0, 0, dp(6))
        }
    }

    private fun hintText(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(Color.parseColor("#5E7280"))
            setPadding(0, dp(6), 0, 0)
        }
    }

    private fun menuButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            isAllCaps = false
            text = label
            textSize = 15f
            setOnClickListener { onClick() }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            params.setMargins(0, dp(4), 0, dp(4))
            layoutParams = params
        }
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            isAllCaps = false
            text = label
            setOnClickListener { onClick() }
            val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            val margin = dp(4)
            params.setMargins(margin, 0, margin, 0)
            layoutParams = params
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------ motion/state

    private fun setBusy(busy: Boolean) {
        progressBar.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun setMicIcon(stop: Boolean) {
        val drawable = getDrawable(if (stop) R.drawable.ic_stop_white else R.drawable.ic_mic_white)
        if (drawable != null) {
            micButton.setCompoundDrawablesWithIntrinsicBounds(drawable, null, null, null)
        }
    }

    private fun setListeningUi(listening: Boolean) {
        if (listening) {
            micButton.text = "Stop"
            micButton.setBackgroundResource(R.drawable.bg_stop_button)
            setMicIcon(stop = true)
            statusDot.setBackgroundResource(R.drawable.bg_dot_recording)
            startPulse()
        } else {
            micButton.text = "Start dictation"
            micButton.setBackgroundResource(R.drawable.bg_primary_button)
            setMicIcon(stop = false)
            statusDot.setBackgroundResource(R.drawable.bg_dot)
            stopPulse()
            setBusy(false)
        }
    }

    private fun startPulse() {
        stopPulse()
        val scaleX = ObjectAnimator.ofFloat(statusDot, View.SCALE_X, 0.7f, 1.3f)
        val scaleY = ObjectAnimator.ofFloat(statusDot, View.SCALE_Y, 0.7f, 1.3f)
        scaleX.repeatCount = ValueAnimator.INFINITE
        scaleX.repeatMode = ValueAnimator.REVERSE
        scaleY.repeatCount = ValueAnimator.INFINITE
        scaleY.repeatMode = ValueAnimator.REVERSE
        pulseSet = AnimatorSet().apply {
            playTogether(scaleX, scaleY)
            duration = 650
            start()
        }
    }

    private fun stopPulse() {
        pulseSet?.cancel()
        pulseSet = null
        if (::statusDot.isInitialized) {
            statusDot.scaleX = 1f
            statusDot.scaleY = 1f
        }
    }

    private fun isBusyStatus(message: String): Boolean =
        message.contains("Preparing") || message.contains("Loading") ||
            message.contains("Detecting") || message.contains("Downloading")

    // ------------------------------------------------------------- behaviour

    private fun prefetchModels() {
        Thread {
            try {
                ModelManager(this).prefetch { message ->
                    runOnUiThread {
                        setBusy(!message.startsWith("Models ready"))
                        if (!dictating) statusText.text = message
                    }
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    setBusy(false)
                    if (!dictating) {
                        statusText.text = "Model preparation failed: ${t.message ?: t.javaClass.simpleName}"
                    }
                }
            }
        }.start()
    }

    private fun toggleMic() {
        if (dictating) {
            session?.stop()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startDictation()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_RECORD_AUDIO)
        }
    }

    @Deprecated("Framework permission callback; this app has no AndroidX dependency.")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_RECORD_AUDIO) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startDictation()
        } else {
            statusText.text = "Microphone permission denied — dictation needs RECORD_AUDIO."
        }
    }

    private fun startDictation() {
        baseText = transcript.text?.toString()?.trimEnd().orEmpty()
        val engine = session ?: VoiceSession(this, object : VoiceSession.Callback {
            override fun onStatus(message: String) {
                runOnUiThread {
                    setBusy(isBusyStatus(message))
                    if (!dictating) statusText.text = message
                }
            }

            override fun onReady(lang: Lang) {
                runOnUiThread {
                    dictating = true
                    setBusy(false)
                    setListeningUi(true)
                    statusText.text = "Listening (${lang.displayName})… speak now."
                }
            }

            override fun onPartial(text: String) {
                runOnUiThread {
                    if (!dictating) return@runOnUiThread
                    val combined = combine(baseText, text)
                    transcript.setText(combined)
                    transcript.setSelection(combined.length)
                }
            }

            override fun onFinal(text: String, lang: Lang) {
                runOnUiThread {
                    dictating = false
                    setListeningUi(false)
                    val combined = combine(baseText, text)
                    transcript.setText(combined)
                    transcript.setSelection(combined.length)
                    statusText.text = if (text.isBlank()) {
                        "Nothing heard — try again."
                    } else {
                        "Done (${lang.displayName})."
                    }
                }
            }

            override fun onError(message: String) {
                runOnUiThread {
                    dictating = false
                    setListeningUi(false)
                    statusText.text = message
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            }

            override fun onStopped() {
                runOnUiThread {
                    dictating = false
                    setListeningUi(false)
                    statusText.text = "Stopped."
                }
            }
        }).also { session = it }

        engine.secondPass = secondPassBox.isChecked
        engine.start(dictLang)
    }

    private fun combine(base: String, next: String): String {
        val cleanBase = base.trimEnd()
        val cleanNext = next.trim()
        return when {
            cleanBase.isEmpty() -> next
            cleanNext.isEmpty() -> cleanBase
            else -> "$cleanBase $cleanNext"
        }
    }

    private fun copyTranscript() {
        val text = transcript.text?.toString().orEmpty()
        if (text.isBlank()) {
            Toast.makeText(this, "Nothing to copy yet", Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("LtsEBD transcript", text))
        ClipboardHistory.add(this, text)
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    private fun shareTranscript() {
        val text = transcript.text?.toString().orEmpty()
        if (text.isBlank()) {
            Toast.makeText(this, "Nothing to share yet", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            putExtra(Intent.EXTRA_SUBJECT, "Voice transcript")
        }
        startActivity(Intent.createChooser(intent, "Share transcript"))
    }

    // ------------------------------------------------- keyboard & overlay tools

    private fun openImeSettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_INPUT_METHOD_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (t: Throwable) {
                // HyperOS builds differ; try the next destination.
            }
        }
        Toast.makeText(
            this,
            "Open Settings → Additional settings → Languages & input → Manage keyboards, then turn on LtsEBD",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun showImePicker() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showInputMethodPicker()
    }

    /** Reflects system keyboard state on the two keyboard buttons (enabled? currently selected?). */
    private fun langChip(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            isAllCaps = false
            text = label
            textSize = 15f
            setOnClickListener { onClick() }
            val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            params.setMargins(dp(3), dp(2), dp(3), dp(6))
            layoutParams = params
        }
    }

    private fun setDictLang(lang: Lang) {
        dictLang = lang
        KeyboardPrefs.setDictationLang(this, lang)
        refreshLangChips()
    }

    private fun refreshLangChips() {
        if (!::langBnButton.isInitialized) return
        langBnButton.setBackgroundResource(
            if (dictLang == Lang.BN) R.drawable.bg_chip_selected else R.drawable.bg_chip
        )
        langEnButton.setBackgroundResource(
            if (dictLang == Lang.EN) R.drawable.bg_chip_selected else R.drawable.bg_chip
        )
        langDeButton.setBackgroundResource(
            if (dictLang == Lang.DE) R.drawable.bg_chip_selected else R.drawable.bg_chip
        )
    }

    private fun updateKeyboardStatus() {
        if (!::enableKeyboardButton.isInitialized || !::switchKeyboardButton.isInitialized) return
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val enabled = imm?.enabledInputMethodList?.any { it.packageName == packageName } == true
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.startsWith(packageName) == true
        enableKeyboardButton.text = if (enabled) {
            "LtsEBD keyboard: enabled ✓ (tap to manage)"
        } else {
            "Enable LtsEBD keyboard"
        }
        switchKeyboardButton.text = if (current) {
            "Current keyboard: LtsEBD ✓"
        } else {
            "Choose input method"
        }
        if (::keyboardStatusDetail.isInitialized) {
            keyboardStatusDetail.text =
                "System recognition: " + if (enabled) {
                    "keyboard found ✓"
                } else {
                    "keyboard NOT found — reinstall the latest APK, then reopen this screen"
                }
        }
    }

    private fun updateOverlayButton() {
        if (!::overlayButton.isInitialized) return
        val granted = Settings.canDrawOverlays(this)
        overlayButton.text = when {
            !granted -> "Floating mic overlay: grant permission"
            overlayRunning -> "Floating mic overlay: ON (tap to stop)"
            else -> "Floating mic overlay: tap to start"
        }
    }

    private fun toggleOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                data = Uri.parse("package:$packageName")
            }
            runCatching { startActivity(intent) }.onFailure {
                Toast.makeText(this, "Open Settings → Apps → LtsEBD → Display over other apps", Toast.LENGTH_LONG).show()
            }
            statusText.text = "Allow \"Display over other apps\" for LtsEBD, then tap the overlay button again."
            return
        }
        val serviceIntent = Intent(this, FloatingMicService::class.java)
        if (overlayRunning) {
            stopService(serviceIntent)
            overlayRunning = false
            statusText.text = "Floating mic stopped."
        } else {
            runCatching { startService(serviceIntent) }.onFailure { error ->
                Toast.makeText(this, "Could not start floating mic: ${error.message}", Toast.LENGTH_LONG).show()
                return
            }
            overlayRunning = true
            statusText.text = "Floating mic on — drag the 🎤 bubble anywhere, tap it to dictate Bangla."
        }
        updateOverlayButton()
    }

    companion object {
        private const val REQUEST_RECORD_AUDIO = 1001
    }
}
