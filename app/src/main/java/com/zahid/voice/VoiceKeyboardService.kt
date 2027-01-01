package com.zahid.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import android.inputmethodservice.InputMethodService

/**
 * Minimal voice-only keyboard (`InputMethodService`): one button per
 * language (বাংলা / English / Deutsch), an Auto (tinylid) button and a
 * microphone toggle. Live partials are shown as composing text; the final
 * transcript is committed with `commitText`.
 *
 * IMEs cannot request the microphone permission themselves, so when
 * RECORD_AUDIO is missing the user is sent to MainActivity to grant it
 * (Android 13-15 require exactly this user-grant activity flow).
 */
class VoiceKeyboardService : InputMethodService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var session: VoiceSession? = null

    /** null = Auto (tinylid). */
    private var selected: Lang? = null

    private var micButton: Button? = null
    private val langButtons = mutableListOf<Pair<Button, Lang?>>()

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = dp(6)
            setPadding(pad, pad, pad, pad)
        }

        fun langButton(label: String, lang: Lang?): Button {
            val button = Button(this).apply {
                text = label
                textSize = 15f
                setOnClickListener {
                    selected = lang
                    refreshButtons()
                }
            }
            val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            val margin = dp(3)
            params.setMargins(margin, 0, margin, 0)
            button.layoutParams = params
            langButtons.add(button to lang)
            root.addView(button)
            return button
        }

        langButton("Auto", null)
        langButton(Lang.BN.displayName, Lang.BN)
        langButton("EN", Lang.EN)
        langButton("DE", Lang.DE)

        micButton = Button(this).apply {
            text = "🎤"
            textSize = 18f
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_primary_button)
            setOnClickListener { toggleMic() }
        }
        val micParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f)
        val micMargin = dp(3)
        micParams.setMargins(micMargin, 0, micMargin, 0)
        micButton?.layoutParams = micParams
        root.addView(micButton)

        refreshButtons()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        refreshButtons()
    }

    override fun onFinishInput() {
        // Keyboard hidden mid-dictation: finish and commit what we have.
        session?.stop()
        super.onFinishInput()
    }

    override fun onDestroy() {
        session?.release()
        session = null
        super.onDestroy()
    }

    private fun toggleMic() {
        val current = session
        if (current != null && current.isRunning) {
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
        // tell whether they still belong to the current session. A local
        // `val engine` cannot be referenced inside its own initializer.
        var engineHolder: VoiceSession? = null
        val engine = VoiceSession(this, object : VoiceSession.Callback {
            override fun onReady(lang: Lang) {
                mainHandler.post { setMicUi(recording = true) }
            }

            override fun onPartial(text: String) {
                mainHandler.post {
                    currentInputConnection?.setComposingText(text, 1)
                }
            }

            override fun onFinal(text: String, lang: Lang) {
                mainHandler.post {
                    setMicUi(recording = false)
                    if (text.isNotBlank()) {
                        currentInputConnection?.apply {
                            commitText(text, 1)
                            finishComposingText()
                        }
                    } else {
                        currentInputConnection?.finishComposingText()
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
                    if (session === engineHolder) {
                        session = null
                        engineHolder?.release()
                        engineHolder = null
                    }
                    Toast.makeText(this@VoiceKeyboardService, message, Toast.LENGTH_LONG).show()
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
        engine.start(selected)
    }

    private fun refreshButtons() {
        for ((button, lang) in langButtons) {
            val isSelected = lang == selected
            button.setBackgroundResource(
                if (isSelected) R.drawable.bg_chip_selected else R.drawable.bg_chip
            )
            button.setTextColor(if (isSelected) Color.parseColor("#0B4A3C") else Color.DKGRAY)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun setMicUi(recording: Boolean) {
        micButton?.apply {
            text = if (recording) "⏹" else "🎤"
            setBackgroundResource(
                if (recording) R.drawable.bg_stop_button else R.drawable.bg_primary_button
            )
        }
    }
}
