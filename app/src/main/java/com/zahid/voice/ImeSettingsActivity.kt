package com.zahid.voice

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Keyboard preferences screen, launched from the system keyboard settings
 * gear icon (method.xml `android:settingsActivity`) and from MainActivity.
 * Values live in [KeyboardPrefs] and are re-read by the IME on every input.
 */
class ImeSettingsActivity : Activity() {

    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun buildUi() {
        val padding = dp(16)
        val appContext = applicationContext

        val title = TextView(this).apply {
            text = "LtsEBD keyboard settings"
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#10222E"))
        }

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#24404A"))
        }

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_status_pill)
            val p = dp(12)
            setPadding(p, dp(10), p, dp(10))
            addView(statusText)
        }
        val statusParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        statusParams.setMargins(0, dp(10), 0, 0)
        statusCard.layoutParams = statusParams

        val togglesCard = cardColumn()
        togglesCard.addView(sectionLabel("TYPING"))
        togglesCard.addView(CheckBox(this).apply {
            text = "Word suggestions above the keys"
            isChecked = KeyboardPrefs.suggestions(appContext)
            setOnCheckedChangeListener { _, checked ->
                KeyboardPrefs.setSuggestions(appContext, checked)
            }
        })
        togglesCard.addView(CheckBox(this).apply {
            text = "Autocorrect while typing (on Space)"
            isChecked = KeyboardPrefs.autocorrect(appContext)
            setOnCheckedChangeListener { _, checked ->
                KeyboardPrefs.setAutocorrect(appContext, checked)
            }
        })
        togglesCard.addView(CheckBox(this).apply {
            text = "Key pop-up preview & vibration"
            isChecked = KeyboardPrefs.keyPreview(appContext) && KeyboardPrefs.haptics(appContext)
            setOnCheckedChangeListener { _, checked ->
                KeyboardPrefs.setKeyPreview(appContext, checked)
                KeyboardPrefs.setHaptics(appContext, checked)
            }
        })
        togglesCard.addView(CheckBox(this).apply {
            text = "Auto-delete clipboard history older than 7 days"
            isChecked = KeyboardPrefs.clipRetentionDays(appContext) > 0
            setOnCheckedChangeListener { _, checked ->
                KeyboardPrefs.setClipRetentionDays(appContext, if (checked) 7 else 0)
            }
        })
        togglesCard.addView(hintText(
            "Voice dictation follows the keyboard layout language: " +
                "বাংলা layout → Bangla model, EN → English model, DE → Deutsch model. " +
                "The bottom-left key (or long-press Space) cycles layouts."
        ))

        val systemCard = cardColumn()
        systemCard.addView(sectionLabel("SYSTEM"))
        systemCard.addView(menuButton("Open Android keyboard settings") { openSystemKeyboardSettings() })
        systemCard.addView(menuButton("Choose input method") { showImePicker() })
        systemCard.addView(hintText(
            "If LtsEBD is missing from the list: Settings → Additional settings → " +
                "Languages & input → Manage keyboards → turn on LtsEBD."
        ))

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(title)
            addView(statusCard)
            addView(withTopMargin(togglesCard, dp(12)))
            addView(withTopMargin(systemCard, dp(12)))
        }

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#EEF3F5"))
            addView(column)
        })
        updateStatus()
    }

    private fun updateStatus() {
        if (!::statusText.isInitialized) return
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val enabled = imm?.enabledInputMethodList?.any { it.packageName == packageName } == true
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.startsWith(packageName) == true
        statusText.text = when {
            current -> "LtsEBD is your current keyboard ✓"
            enabled -> "LtsEBD keyboard is enabled — tap “Choose input method” to switch to it."
            else -> "LtsEBD keyboard is not enabled yet — use “Open Android keyboard settings” and turn it on."
        }
    }

    private fun openSystemKeyboardSettings() {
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
