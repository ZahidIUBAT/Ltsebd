package com.zahid.voice

import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * Floating Bangla dictation bubble + popup (screen overlay).
 *
 * A draggable mic bubble floats over other apps. Tapping it opens a small
 * popup: speak Bangla, watch the live transcript, and on stop the final
 * text is copied to the clipboard so it can be pasted into ANY app's text
 * field. (Android deliberately does not let overlay windows inject text
 * into another app's editor — only an IME can commit text — so clipboard
 * is the honest, permission-light route; the LtsEBD keyboard itself
 * commits directly when you type/dictate inside an editor.)
 *
 * Requires the user-granted "Display over other apps" permission
 * (Settings.canDrawOverlays). Started/stopped from MainActivity.
 * The bubble is FLAG_NOT_FOCUSABLE (touch-only); the popup deliberately
 * takes input focus when tapped so Android lets this app write to the
 * clipboard (background clipboard access is blocked since Android 10).
 * Side effect: the editor underneath loses focus while the popup is up —
 * its keyboard hides, then returns when the popup closes. For dictation
 * that inserts text directly, use the LtsEBD keyboard instead.
 *
 * Bubble: drag to move (snaps to the nearest screen edge on release);
 * long-press (~0.7 s) hides it — reopen from the LtsEBD app or keyboard.
 * The popup transcript is editable before copying.
 */
class FloatingMicService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager

    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var popupView: View? = null
    private var popupStatus: TextView? = null
    private var popupText: EditText? = null
    private var popupMicButton: Button? = null

    private var session: VoiceSession? = null
    private var capturing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        showBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (bubbleView == null) showBubble()
        return START_STICKY
    }

    override fun onDestroy() {
        endSession()
        removePopup()
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        bubbleView = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ bubble

    private fun showBubble() {
        if (bubbleView != null) return
        val metrics = resources.displayMetrics
        val bubble = Button(this).apply {
            isAllCaps = false
            text = "🎤"
            textSize = 24f
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_bubble)
            elevation = dp(6).toFloat()
            setPadding(0, 0, 0, 0)
            minimumWidth = 0
            minimumHeight = 0
        }
        val params = WindowManager.LayoutParams(
            dp(60), dp(60),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = metrics.widthPixels - dp(60) - dp(12)
            y = (metrics.heightPixels * 0.45f).toInt()
        }
        bubbleParams = params
        bubble.setOnTouchListener(BubbleDragListener(params) { togglePopup() })
        windowManager.addView(bubble, params)
        bubbleView = bubble
    }

    private inner class BubbleDragListener(
        private val params: WindowManager.LayoutParams,
        private val onTap: () -> Unit
    ) : View.OnTouchListener {
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false
        private val longPressHandler = Handler(Looper.getMainLooper())
        private var longPressRunnable: Runnable? = null

        private fun cancelLongPress() {
            longPressRunnable?.let { longPressHandler.removeCallbacks(it) }
            longPressRunnable = null
        }

        private fun snapToEdge(view: View) {
            val width = resources.displayMetrics.widthPixels
            val bubbleWidth = dp(60)
            val centerX = params.x + bubbleWidth / 2
            params.x = if (centerX < width / 2) dp(4) else width - bubbleWidth - dp(4)
            params.y = params.y.coerceAtLeast(0)
            runCatching { windowManager.updateViewLayout(view, params) }
        }

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    cancelLongPress()
                    val hideBubble = Runnable {
                        Toast.makeText(
                            this@FloatingMicService,
                            "Floating mic hidden — reopen from the LtsEBD app",
                            Toast.LENGTH_SHORT
                        ).show()
                        this@FloatingMicService.stopSelf()
                    }
                    longPressRunnable = hideBubble
                    longPressHandler.postDelayed(hideBubble, 700)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (abs(dx) > dp(8) || abs(dy) > dp(8)) {
                        moved = true
                        cancelLongPress()
                    }
                    if (moved) {
                        params.x = startX + dx
                        params.y = startY + dy
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    cancelLongPress()
                    if (moved) snapToEdge(view) else onTap()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelLongPress()
                    return true
                }
            }
            return false
        }
    }

    // ------------------------------------------------------------------ popup

    private fun togglePopup() {
        if (popupView != null) removePopup() else showPopup()
    }

    private fun showPopup() {
        if (popupView != null) return
        val padding = dp(16)

        val title = TextView(this).apply {
            text = "LtsEBD voice dictation"
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#10222E"))
        }

        popupStatus = TextView(this).apply {
            text = "Tap Start, then speak Bangla."
            textSize = 13f
            setTextColor(Color.parseColor("#5E7280"))
        }

        popupText = EditText(this).apply {
            hint = "Dictated text appears here — tap to edit before copying."
            textSize = 17f
            gravity = Gravity.TOP or Gravity.START
            minLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextColor(Color.parseColor("#10222E"))
            setPadding(0, dp(8), 0, dp(8))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundResource(R.drawable.bg_card)
            setPadding(dp(10), 0, dp(10), 0)
            addView(popupText)
        }
        val scrollParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(120)
        )
        scrollParams.setMargins(0, dp(10), 0, dp(10))
        scroll.layoutParams = scrollParams

        popupMicButton = Button(this).apply {
            isAllCaps = false
            text = "🎤 Start"
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_primary_button)
            setOnClickListener { toggleCapture() }
        }

        val copyButton = Button(this).apply {
            isAllCaps = false
            text = "Copy"
            setOnClickListener {
                val text = popupText?.text?.toString().orEmpty()
                if (text.isBlank()) {
                    popupStatus?.text = "Nothing to copy yet — dictate first."
                } else {
                    copyToClipboard(text)
                    popupStatus?.text = "Copied — paste it anywhere."
                }
            }
        }

        val clearButton = Button(this).apply {
            isAllCaps = false
            text = "Clear"
            setOnClickListener { popupText?.setText("") }
        }

        val closeButton = Button(this).apply {
            isAllCaps = false
            text = "Close"
            setOnClickListener { removePopup() }
        }

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(popupMicButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f))
            addView(copyButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f))
            addView(clearButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f))
            addView(closeButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f))
        }

        val popup = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card)
            setPadding(padding, padding, padding, padding)
            elevation = dp(6).toFloat()
            addView(title)
            addView(popupStatus)
            addView(scroll)
            addView(buttons)
        }

        // Focusable on purpose (no FLAG_NOT_FOCUSABLE): a focused window is
        // allowed to write the clipboard on Android 10+. See class doc.
        val params = WindowManager.LayoutParams(
            dp(330), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            0,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(90)
        }
        windowManager.addView(popup, params)
        popupView = popup
    }

    private fun removePopup() {
        popupView?.let { runCatching { windowManager.removeView(it) } }
        popupView = null
        popupStatus = null
        popupText = null
        popupMicButton = null
        if (capturing) endSession()
    }

    // --------------------------------------------------------------- dictation

    private fun toggleCapture() {
        if (capturing) {
            session?.stop()
        } else {
            startCapture()
        }
    }

    private fun startCapture() {
        if (session != null) return
        val engine = VoiceSession(applicationContext, object : VoiceSession.Callback {
            override fun onStatus(message: String) {
                mainHandler.post { popupStatus?.text = message }
            }

            override fun onReady(lang: Lang) {
                mainHandler.post {
                    capturing = true
                    popupMicButton?.text = "⏹ Stop"
                    popupMicButton?.setBackgroundResource(R.drawable.bg_stop_button)
                    popupStatus?.text = "Listening… speak now."
                }
            }

            override fun onPartial(text: String) {
                mainHandler.post {
                    popupText?.setText(text)
                    popupText?.setSelection(text.length)
                }
            }

            override fun onFinal(text: String, lang: Lang) {
                mainHandler.post {
                    popupText?.setText(text)
                    capturing = false
                    popupMicButton?.text = "🎤 Start"
                    popupMicButton?.setBackgroundResource(R.drawable.bg_primary_button)
                    if (text.isBlank()) {
                        popupStatus?.text = "Nothing heard — try again."
                    } else {
                        copyToClipboard(text)
                        popupStatus?.text = "Copied ✓ — paste it anywhere (long-press → Paste)."
                    }
                    endSession()
                }
            }

            override fun onError(message: String) {
                mainHandler.post {
                    capturing = false
                    popupMicButton?.text = "🎤 Start"
                    popupMicButton?.setBackgroundResource(R.drawable.bg_primary_button)
                    popupStatus?.text = message
                    endSession()
                }
            }

            override fun onStopped() {
                mainHandler.post {
                    capturing = false
                    popupMicButton?.text = "🎤 Start"
                    popupMicButton?.setBackgroundResource(R.drawable.bg_primary_button)
                    if (popupStatus?.text?.toString()?.startsWith("Listening") == true) {
                        popupStatus?.text = "Stopped."
                    }
                    endSession()
                }
            }
        })
        session = engine
        engine.start(KeyboardPrefs.dictationLang(this))
    }

    private fun endSession() {
        capturing = false
        session?.release()
        session = null
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("LtsEBD Bangla text", text))
        ClipboardHistory.add(this, text)
        Toast.makeText(this, "Copied — paste anywhere", Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
