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
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.text.InputType
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Standalone dictation UI: language chips (বাংলা / English / Deutsch / Auto),
 * microphone toggle, editable transcript with Copy / Share / Clear.
 *
 * On first launch the bundled model packs are unpacked from APK assets
 * on a background thread so that no dictation session has to wait on
 * preparation mid-speech. The app has no INTERNET permission: audio and
 * transcripts never leave the device.
 *
 * UI is built programmatically (no AndroidX dependency in this app).
 * Motion: the status dot pulses while dictating, a progress bar shows
 * while models prepare, and the mic button swaps icon/color between
 * Start (teal + mic) and Stop (red + stop) states.
 */
class MainActivity : Activity() {

    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var radioBn: RadioButton
    private lateinit var radioEn: RadioButton
    private lateinit var radioDe: RadioButton
    private lateinit var radioAuto: RadioButton
    private lateinit var secondPassBox: CheckBox
    private lateinit var micButton: Button
    private lateinit var transcript: EditText

    private var pulseSet: AnimatorSet? = null

    private var session: VoiceSession? = null

    @Volatile
    private var dictating = false

    /** Text that existed before dictation started; partials/finals append after it. */
    private var baseText = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        prefetchModels()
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

        val title = TextView(this).apply {
            text = "LtsEBD — Voice Typing (bn · en · de)"
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#10222E"))
        }

        statusDot = View(this).apply {
            setBackgroundResource(R.drawable.bg_dot)
        }
        val dotParams = LinearLayout.LayoutParams(dp(12), dp(12))
        dotParams.gravity = Gravity.CENTER_VERTICAL
        statusDot.layoutParams = dotParams

        statusText = TextView(this).apply {
            text = "Models are bundled in the app — works fully offline, no internet needed. " +
                "On Xiaomi/HyperOS, also allow Autostart and set Battery saver to " +
                "\"No restrictions\" for this app so dictation is not killed in the background."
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

        radioBn = radioButton(Lang.BN.displayName)
        radioEn = radioButton(Lang.EN.displayName)
        radioDe = radioButton(Lang.DE.displayName)
        radioAuto = radioButton("Auto")
        val allRadios = listOf(radioBn, radioEn, radioDe, radioAuto)
        for (radio in allRadios) {
            radio.setOnClickListener {
                for (other in allRadios) {
                    if (other !== radio) other.isChecked = false
                }
            }
        }
        radioAuto.isChecked = true
        val radioRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(radioBn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(radioEn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val radioRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(radioDe, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(radioAuto, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        secondPassBox = CheckBox(this).apply {
            text = "High-accuracy second pass (slower, uses more battery)"
            textSize = 14f
            isChecked = true
        }

        val languageCard = cardColumn()
        languageCard.addView(sectionLabel("LANGUAGE"))
        languageCard.addView(radioRow1)
        languageCard.addView(radioRow2)
        languageCard.addView(secondPassBox)

        micButton = Button(this).apply {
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
        micParams.setMargins(0, dp(14), 0, 0)
        micButton.layoutParams = micParams

        transcript = EditText(this).apply {
            hint = "Your transcript appears here — you can edit it before copying or sharing."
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
            addView(withTopMargin(languageCard, dp(12)))
            addView(micButton)
            addView(withTopMargin(transcriptCard, dp(12)))
            addView(actions)
        }

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#EEF3F5"))
            addView(column)
        }
        setContentView(scroll)
        setListeningUi(false)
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

    private fun radioButton(label: String): RadioButton {
        return RadioButton(this).apply {
            text = label
            textSize = 16f
            setPadding(dp(4), dp(8), dp(8), dp(8))
        }
    }

    private fun setRadiosEnabled(enabled: Boolean) {
        radioBn.isEnabled = enabled
        radioEn.isEnabled = enabled
        radioDe.isEnabled = enabled
        radioAuto.isEnabled = enabled
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setOnClickListener { onClick() }
            val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            val margin = dp(4)
            params.setMargins(margin, 0, margin, 0)
            layoutParams = params
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun selectedLang(): Lang? = when {
        radioBn.isChecked -> Lang.BN
        radioEn.isChecked -> Lang.EN
        radioDe.isChecked -> Lang.DE
        else -> null // Auto
    }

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

    // -------------------------------------------------------------- behaviour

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
                    setRadiosEnabled(false)
                    statusText.text = "Listening (${lang.displayName})…"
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
                    setRadiosEnabled(true)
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

            override fun onAutoDetected(lang: Lang) {
                runOnUiThread {
                    setBusy(true)
                    statusText.text = "Detected ${lang.displayName} — loading…"
                }
            }

            override fun onError(message: String) {
                runOnUiThread {
                    dictating = false
                    setListeningUi(false)
                    setRadiosEnabled(true)
                    statusText.text = message
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            }

            override fun onStopped() {
                runOnUiThread {
                    dictating = false
                    setListeningUi(false)
                    setRadiosEnabled(true)
                    statusText.text = "Stopped."
                }
            }
        }).also { session = it }

        engine.secondPass = secondPassBox.isChecked
        engine.start(selectedLang())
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

    companion object {
        private const val REQUEST_RECORD_AUDIO = 1001
    }
}
