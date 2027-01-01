package com.example.tinyasrvoice

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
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
 */
class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var chipGroup: RadioGroup
    private lateinit var secondPassBox: CheckBox
    private lateinit var micButton: Button
    private lateinit var transcript: EditText

    private var session: VoiceSession? = null

    @Volatile
    private var dictating = false

    /** Text that existed before dictation started; partials/finals append after it. */
    private var baseText = ""

    private val radioBnId = View.generateViewId()
    private val radioEnId = View.generateViewId()
    private val radioDeId = View.generateViewId()
    private val radioAutoId = View.generateViewId()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        prefetchModels()
    }

    override fun onDestroy() {
        session?.release()
        session = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        val padding = dp(16)

        val title = TextView(this).apply {
            text = "Voice Typing — bn · en · de"
            textSize = 22f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

        statusText = TextView(this).apply {
            text = "Models are bundled in the app — works fully offline, no internet needed. " +
                "On Xiaomi/HyperOS, also allow Autostart and set Battery saver to " +
                "\"No restrictions\" for this app so dictation is not killed in the background."
            textSize = 14f
            setPadding(0, dp(6), 0, dp(6))
        }

        chipGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(radioButton(radioBnId, Lang.BN.displayName))
            addView(radioButton(radioEnId, Lang.EN.displayName))
            addView(radioButton(radioDeId, Lang.DE.displayName))
            addView(radioButton(radioAutoId, "Auto"))
            check(radioAutoId)
        }

        secondPassBox = CheckBox(this).apply {
            text = "High-accuracy second pass (slower, uses more battery)"
            isChecked = true
        }

        micButton = Button(this).apply {
            text = "🎤 Start dictation"
            textSize = 18f
            setOnClickListener { toggleMic() }
        }

        transcript = EditText(this).apply {
            hint = "Your transcript appears here — you can edit it before copying or sharing."
            gravity = Gravity.TOP
            minLines = 6
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }

        val copyButton = actionButton("Copy") { copyTranscript() }
        val shareButton = actionButton("Share") { shareTranscript() }
        val clearButton = actionButton("Clear") {
            transcript.setText("")
            baseText = ""
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(copyButton)
            addView(shareButton)
            addView(clearButton)
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(title)
            addView(statusText)
            addView(chipGroup)
            addView(secondPassBox)
            addView(micButton)
            addView(transcript, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            addView(actions)
        }

        val scroll = ScrollView(this).apply { addView(column) }
        setContentView(scroll)
    }

    private fun radioButton(id: Int, label: String): RadioButton {
        return RadioButton(this).apply {
            this.id = id
            text = label
            textSize = 16f
        }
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

    private fun selectedLang(): Lang? = when (chipGroup.checkedRadioButtonId) {
        radioBnId -> Lang.BN
        radioEnId -> Lang.EN
        radioDeId -> Lang.DE
        else -> null // Auto
    }

    // -------------------------------------------------------------- behaviour

    private fun prefetchModels() {
        Thread {
            try {
                ModelManager(this).prefetch { message ->
                    runOnUiThread {
                        if (!dictating) statusText.text = message
                    }
                }
            } catch (t: Throwable) {
                runOnUiThread {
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
                runOnUiThread { if (!dictating) statusText.text = message }
            }

            override fun onReady(lang: Lang) {
                runOnUiThread {
                    dictating = true
                    micButton.text = "⏹ Stop"
                    chipGroup.isEnabled = false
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
                    micButton.text = "🎤 Start dictation"
                    chipGroup.isEnabled = true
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
                runOnUiThread { statusText.text = "Detected ${lang.displayName} — loading…" }
            }

            override fun onError(message: String) {
                runOnUiThread {
                    dictating = false
                    micButton.text = "🎤 Start dictation"
                    chipGroup.isEnabled = true
                    statusText.text = message
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                }
            }

            override fun onStopped() {
                runOnUiThread {
                    dictating = false
                    micButton.text = "🎤 Start dictation"
                    chipGroup.isEnabled = true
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
        clipboard.setPrimaryClip(ClipData.newPlainText("Ltsebd Voice transcript", text))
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
