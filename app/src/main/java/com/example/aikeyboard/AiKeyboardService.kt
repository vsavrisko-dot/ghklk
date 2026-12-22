package com.example.aikeyboard

import android.Manifest
import android.content.ClipDescription
import android.content.Context
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import java.io.File
import org.json.JSONArray
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.sqrt

class AiKeyboardService : InputMethodService() {

    private enum class Mode { UK, EN, SYM, EMOJI, GIF }
    private enum class Voice { IDLE, RECORDING, BUSY }

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val recorder = Recorder()
    private val engine = WhisperEngine()
    private lateinit var sounds: KeySounds

    @Volatile private var dictUk: Dict? = null
    @Volatile private var dictEn: Dict? = null
    @Volatile private var dictError: String? = null
    @Volatile private var tail = ""

    private lateinit var shell: FrameLayout
    private lateinit var root: LinearLayout
    private var bubble: TextView? = null
    private var statusView: TextView? = null
    private var stripBox: LinearLayout? = null
    private var sugViews: List<TextView> = emptyList()

    private var mode = Mode.UK
    private var letterMode = Mode.UK
    private var shift = false
    private var caps = false
    private var lastShiftTap = 0L
    private var voice = Voice.IDLE
    private var pending = 0
    private var statusText = ""
    private var emojiCat = 0
    private var suggestions: List<String> = emptyList()
    private var undo: Triple<String, String, String>? = null
    private var vocabCache = Vocabulary("")
    private val learned = HashSet<String>()
    private val mem by lazy { UserMem(this) }

    // проміжне розпізнавання (текст з'являється ще під час фрази)
    private var partialBusy = false
    private var partialsOn = true
    private var segSeq = 0
    private var lastPartialLen = 0
    private var composingActive = false

    // онлайн-розпізнавання (Gemini Live, коли є інтернет і ключ)
    @Volatile private var gemini: GeminiLive? = null
    private var geminiGen = 0
    private var onlineActive = false
    private var onlineErrors = 0
    private val finishOnlineTask = Runnable { endOnline() }

    // буфер обміну: скопійований текст над цифрами
    private val clipHistory = ArrayList<String>()     // найновіші першими
    private val clipBlocked = ArrayList<String>()     // видалені користувачем: не додавати знову
    private var clipMgr: ClipboardManager? = null
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (readClip()) { if (::root.isInitialized && voice == Voice.IDLE) render() }
    }

    // панель інструментів, довге натискання, GIF
    private var toolbarOpen = false
    private var toolbarBox: LinearLayout? = null
    private var sugLabels: List<String> = emptyList()
    private var altBar: LinearLayout? = null
    private var altActive = false
    private var altItems: List<String> = emptyList()
    private var altSel = 0
    private var altLeftScreen = 0
    private var altCell = 0
    private var numRowOn = true
    private var gifs: List<Gif> = emptyList()
    private var gifQuery = ""
    private var gifSearching = false
    private var gifStatus = ""
    private var gifToken = 0
    private var gifBox: FrameLayout? = null
    private var gifQueryView: TextView? = null
    private val gifCache = LruCache<String, Bitmap>(60)
    private val gifPool = Executors.newFixedThreadPool(3)
    private val gifSearchTask = Runnable { runGifSearch(gifQuery) }

    // ШІ-виправлення речень (Gemini)
    private val aiPool = Executors.newSingleThreadExecutor()
    private var aiUndo: Triple<Int, String, String>? = null   // початок, оригінал, виправлене
    private var lastAiSent = ""
    private var aiAuto = true

    // швидкий друк: клавіші змінюють регістр «на місці», без перемальовування
    private val letterViews = ArrayList<Pair<TextView, String>>()
    private var shiftView: KeyView? = null
    private var bubbleDirty = true
    private var suggestOn = true
    private var autocorrectOn = true
    private var autoCapPref = true
    private val refreshTask = Runnable { updateSuggestions() }

    // видалення: жести
    private var backHeld = false
    private var renderPending = false
    private var lastBackUp = 0L
    private var backDownAt = 0L
    private var holdTask: Runnable? = null
    private var repeatTask: Runnable? = null

    // стиль і відгук
    private var pal = Themes.palette("auto", false)
    private var tf: Typeface = Typeface.DEFAULT
    private var keyH = 48
    private var gap = 3
    private var radius = 8
    private var fontSp = 20
    private var soundOn = true
    private var soundVol = 0.5f
    private var hapticOn = true
    private var hapticMs = 15L
    private var swipeLang = false
    private var spaceDownX = 0f
    private var spaceSwiped = false
    private var vibrator: Vibrator? = null
    private val wordBuf = StringBuilder()          // слово, яке набрали самі (запасний варіант, якщо редактор не віддає текст)
    private var revertedWord: String? = null
    private var previewOn = true

    // ---------- життєвий цикл ----------

    override fun onCreate() {
        super.onCreate()
        sounds = KeySounds(this)
        vibrator = findVibrator()
        runCatching { sounds.init() }
        clipMgr = getSystemService(ClipboardManager::class.java)
        runCatching { clipMgr?.addPrimaryClipChangedListener(clipListener) }
        Thread {
            runCatching { dictUk = Dict.load(this, "uk_words.txt", UK_ALPHA) }.onFailure { dictError = it.message }
            runCatching { dictEn = Dict.load(this, "en_words.txt", EN_ALPHA) }
            ui.post {
                pushUserWords()
                updateSuggestions()
                if (dictUk == null) flash("Словник підказок не завантажився: " + dictError)
            }
        }.start()
    }

    override fun onCreateInputView(): View {
        shell = FrameLayout(this).apply { isMotionEventSplittingEnabled = true }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isMotionEventSplittingEnabled = true
        }
        shell.addView(root, FrameLayout.LayoutParams(-1, -2))
        bubble = TextView(this).apply {
            gravity = Gravity.CENTER
            visibility = View.INVISIBLE
            elevation = dp(8).toFloat()
        }
        shell.addView(bubble, FrameLayout.LayoutParams(dp(56), dp(64)))
        altBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.INVISIBLE
            elevation = dp(10).toFloat()
        }
        shell.addView(altBar, FrameLayout.LayoutParams(-2, -2))
        render()
        return shell
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        vocabCache = Vocabulary(Prefs.vocab(this))
        learned.clear()
        learned.addAll(Prefs.prefs(this).getStringSet("learned", emptySet()) ?: emptySet())
        mem.load()
        pushUserWords()
        undo = null
        wordBuf.setLength(0)
        revertedWord = null
        if (mode != Mode.UK && mode != Mode.EN) mode = letterMode
        gifSearching = false
        toolbarOpen = false
        loadClipHistory()
        readClip()
        if (!caps) shift = autoCapOn() && needCap()
        if (::root.isInitialized) render()   // застосувати змінені налаштування
        // Завантажуємо модель наперед, щоб перше диктування не чекало
        val model = Prefs.modelFile(this)
        if (model.exists()) worker.execute { runCatching { engine.ensureLoaded(model) } }
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(
            oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd
        )
        // курсор перестрибнув (не наш власний друк): локальний буфер слова вже недійсний
        if (abs(newSelStart - oldSelStart) > 1) wordBuf.setLength(0)
        if (::root.isInitialized) scheduleRefresh()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        hideBubble()
        stopBackRepeat()
        if (gemini != null) {
            recorder.stop()
            currentInputConnection?.finishComposingText()
            composingActive = false
            destroyOnline()
            voice = Voice.IDLE
            statusText = ""
            render()
        }
        if (voice == Voice.RECORDING) {
            ui.removeCallbacks(partialTick)
            recorder.stop()
            currentInputConnection?.finishComposingText()
            composingActive = false
            voice = if (pending > 0) Voice.BUSY else Voice.IDLE
            statusText = ""
            render()
        }
    }

    override fun onDestroy() {
        ui.removeCallbacks(partialTick)
        stopBackRepeat()
        runCatching { clipMgr?.removePrimaryClipChangedListener(clipListener) }
        destroyOnline()
        recorder.stop()
        sounds.release()
        worker.execute { engine.release() }
        worker.shutdown()
        super.onDestroy()
    }

    private fun pushUserWords() {
        val w = vocabCache.allWords() + learned + mem.plainWords()
        dictUk?.setUserWords(w)
        dictEn?.setUserWords(w)
    }

    // ---------- стиль і малювання ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun loadStyle() {
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        pal = Themes.palette(Prefs.str(this, "theme", "auto"), dark)
        tf = Typeface.create(
            Prefs.str(this, "font", "sans-serif"),
            if (Prefs.bool(this, "bold", false)) Typeface.BOLD else Typeface.NORMAL
        )
        keyH = Prefs.int(this, "keyH", 50)
        gap = Prefs.int(this, "gap", 3)
        radius = Prefs.int(this, "radius", 10)
        fontSp = Prefs.int(this, "fontSp", 20)
        soundOn = Prefs.bool(this, "sound", true)
        soundVol = Prefs.int(this, "soundVol", 50) / 100f
        hapticOn = Prefs.bool(this, "haptic", true)
        hapticMs = Prefs.int(this, "hapticMs", 15).toLong()
        swipeLang = Prefs.bool(this, "swipeLang", false)
        previewOn = Prefs.bool(this, "preview", true)
        partialsOn = Prefs.bool(this, "partials", true)
        suggestOn = Prefs.bool(this, "suggest", true)
        autocorrectOn = Prefs.bool(this, "autocorrect", true)
        autoCapPref = Prefs.bool(this, "autocap", true)
        numRowOn = Prefs.bool(this, "numrow", true)
        aiAuto = Prefs.bool(this, "ai", true) && Prefs.str(this, "aiTrigger", "auto") == "auto"
        bubbleDirty = true
    }

    private fun rounded(color: Int, pill: Boolean = false) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = if (pill) dp(40).toFloat() else dp(radius).toFloat()
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun m(x: Int, y: Int) = (x + (y - x) * t).toInt()
        return Color.rgb(
            m(Color.red(a), Color.red(b)),
            m(Color.green(a), Color.green(b)),
            m(Color.blue(a), Color.blue(b))
        )
    }

    /** Фон клавіші: заокруглений прямокутник з відступом (inset), щоб сама клавіша займала всю комірку. */
    private fun keyBg(kv: KeyView, color: Int, pill: Boolean): Drawable {
        val d = rounded(color, pill)
        return if (kv.inset > 0) InsetDrawable(d, kv.inset) else d
    }

    private fun pressVisual(v: View, on: Boolean) {
        val kv = v as? KeyView ?: return
        v.background = keyBg(kv, if (on) blend(kv.fill, pal.accent, 0.35f) else kv.fill, kv.pill)
    }

    @Suppress("DEPRECATION")
    private fun findVibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java)?.defaultVibrator
        else getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    /** Вібрація напряму через вібромотор: не залежить від системного налаштування «вібрація при дотику». */
    private fun buzz(ms: Long = hapticMs) {
        val vb = vibrator ?: return
        try {
            if (vb.hasVibrator()) vb.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    private fun feedback(v: View?, kind: Int) {
        if (soundOn) sounds.play(kind, soundVol)
        if (hapticOn) buzz()
    }

    private fun showBubble(anchor: View, label: String) {
        val b = bubble ?: return
        val w = maxOf(anchor.width + dp(10), dp(52))
        val h = dp(keyH) + dp(16)
        if (bubbleDirty) {
            b.typeface = tf
            b.textSize = fontSp * 1.5f
            b.setTextColor(pal.text)
            b.background = GradientDrawable().apply {
                setColor(pal.key)
                cornerRadius = dp(radius + 4).toFloat()
                setStroke(dp(2), pal.accent)
            }
            bubbleDirty = false
        }
        b.text = label
        val lp = b.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            b.layoutParams = lp
        }
        val a = IntArray(2)
        val s = IntArray(2)
        anchor.getLocationInWindow(a)
        shell.getLocationInWindow(s)
        val maxX = (shell.width - w).coerceAtLeast(0)
        val x = (a[0] - s[0] + anchor.width / 2 - w / 2).coerceIn(0, maxX)
        val y = maxOf(0, a[1] - s[1] - h + dp(6) + dp(gap))
        b.translationX = x.toFloat()
        b.translationY = y.toFloat()
        b.visibility = View.VISIBLE
    }

    private fun hideBubble() { bubble?.visibility = View.INVISIBLE }

    private fun render() {
        stopBackRepeat()
        hideBubble()
        hideAlt()
        letterViews.clear()
        shiftView = null
        gifBox = null
        gifQueryView = null
        loadStyle()
        root.removeAllViews()
        root.setBackgroundColor(pal.bg)
        root.setPadding(0, 0, 0, dp(2))
        val panel = mode == Mode.EMOJI || mode == Mode.GIF
        root.addView(if (panel) panelTabs() else topBar())
        if (!panel) clipRow()?.let { root.addView(it) }
        if (numRowOn && (mode == Mode.UK || mode == Mode.EN)) root.addView(numberRow())
        when (mode) {
            Mode.UK -> letters(UK_ROWS, true)
            Mode.EN -> letters(EN_ROWS, true)
            Mode.SYM -> letters(SYM_ROWS, false)
            Mode.EMOJI -> emojiPanel()
            Mode.GIF -> gifPanel()
        }
        if (!panel) root.addView(bottomRow())
        updateSuggestions()
    }

    private fun key(
        label: String,
        weight: Float = 1f,
        special: Boolean = false,
        bg: Int? = null,
        fg: Int? = null,
        pill: Boolean = false,
        heightFactor: Float = 1f,
        kind: Int = 2,
        preview: Boolean = false,
        onDown: Boolean = false,
        hint: String? = null,
        alts: List<String> = emptyList(),
        onLong: (() -> Unit)? = null,
        touch: View.OnTouchListener? = null,
        onTap: () -> Unit
    ): KeyView = KeyView(this).apply {
        val f = bg ?: if (special) pal.special else pal.key
        fill = f
        inset = dp(gap)
        this.pill = pill
        this.hint = hint
        hintColor = Color.argb(150, Color.red(pal.text), Color.green(pal.text), Color.blue(pal.text))
        text = label
        gravity = Gravity.CENTER
        typeface = tf
        textSize = fontSp.toFloat()
        setTextColor(fg ?: if (bg != null) pal.enterText else pal.text)
        background = keyBg(this, f, pill)
        // без зовнішніх відступів: комірка клавіші включає проміжок, тож «мертвих» зон між клавішами немає
        layoutParams = LinearLayout.LayoutParams(0, dp((keyH * heightFactor).toInt()) + 2 * dp(gap), weight)
        if (touch != null) {
            setOnTouchListener(touch)
        } else {
            var longTask: Runnable? = null
            var longFired = false
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        longFired = false
                        pressVisual(v, true)
                        feedback(v, kind)
                        if (preview && previewOn) showBubble(v, (v as TextView).text.toString())
                        val up = shift || caps
                        if (onDown) onTap()   // літера вводиться одразу, без очікування відпускання
                        if (alts.isNotEmpty() || onLong != null) {
                            val t = Runnable {
                                longFired = true
                                hideBubble()
                                if (hapticOn) buzz(35)
                                if (onLong != null) onLong()
                                else {
                                    altActive = true
                                    showAlt(v, alts.map { if (up) it.uppercase() else it })
                                }
                            }
                            longTask = t
                            ui.postDelayed(t, 380)
                        }
                    }
                    MotionEvent.ACTION_MOVE -> if (altActive) moveAlt(e.rawX)
                    MotionEvent.ACTION_UP -> {
                        longTask?.let { ui.removeCallbacks(it) }
                        pressVisual(v, false)
                        hideBubble()
                        if (altActive) {
                            val pick = altItems.getOrNull(altSel)
                            altActive = false
                            hideAlt()
                            if (pick != null) { if (onDown) replaceLast(pick) else typeKeyChar(pick) }
                        } else if (!longFired && !onDown) {
                            val m = dp(gap + 2)
                            if (e.x >= -m && e.x <= v.width + m && e.y >= -m && e.y <= v.height + m) onTap()
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        longTask?.let { ui.removeCallbacks(it) }
                        pressVisual(v, false)
                        hideBubble()
                        if (altActive) { altActive = false; hideAlt() }
                    }
                }
                true
            }
        }
    }

    private fun row(views: List<View>) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        isMotionEventSplittingEnabled = true
        views.forEach { addView(it) }
    }

    private fun micKey(): KeyView {
        val mic = key(
            when (voice) { Voice.RECORDING -> "⏹"; Voice.BUSY -> "…"; else -> "🎤" },
            bg = when (voice) { Voice.RECORDING -> RED; Voice.BUSY -> GRAY; else -> pal.accent },
            fg = if (voice == Voice.IDLE) pal.enterText else Color.WHITE,
            pill = true
        ) { onMic() }
        mic.inset = 0
        mic.background = rounded(mic.fill, true)
        mic.layoutParams = LinearLayout.LayoutParams(dp(60), dp(40)).apply {
            setMargins(dp(4), dp(2), dp(2), dp(2))
        }
        return mic
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(pal.special)
        layoutParams = LinearLayout.LayoutParams(dp(1), dp(22)).apply { gravity = Gravity.CENTER_VERTICAL }
    }

    // верхня панель: кнопка панелі інструментів, підказки слів, мікрофон у правому куті
    private fun topBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, dp(44))
            isMotionEventSplittingEnabled = true
        }
        val toggle = key(if (toolbarOpen) "‹" else "⋯") { toolbarOpen = !toolbarOpen; render() }
        toggle.inset = 0
        toggle.fill = pal.bg
        toggle.background = rounded(pal.bg)
        toggle.layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
        bar.addView(toggle)

        val frame = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(0, -1, 1f) }
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        sugViews = List(3) { i ->
            TextView(this).apply {
                gravity = Gravity.CENTER
                textSize = 17f
                typeface = tf
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(pal.text)
                layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
                setOnClickListener { feedback(it, 2); onSuggestionTap(i) }
            }
        }
        sugViews.forEachIndexed { i, tv ->
            if (i > 0) strip.addView(divider())
            strip.addView(tv)
        }
        stripBox = strip

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            visibility = View.GONE
        }
        fun tool(label: String, f: () -> Unit) {
            toolbar.addView(key(label, 1f, false, heightFactor = 0.62f) { f() })
        }
        tool("😊") { mode = Mode.EMOJI; render() }
        tool("GIF") { openGif() }
        tool("📋") {
            readClip()
            val t = clipHistory.firstOrNull()
            if (t != null) commit(t) else flash("Буфер обміну порожній")
        }
        tool("✨") { aiFix(true) }
        tool("↩") { if (aiUndo != null) undoAi() else flash("Немає що повертати") }
        tool("⚙") { openApp() }
        toolbarBox = toolbar

        statusView = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(pal.text)
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            visibility = View.GONE
            setOnClickListener { undoAi() }
        }
        frame.addView(strip)
        frame.addView(toolbar)
        frame.addView(statusView)
        bar.addView(frame)
        bar.addView(micKey())
        return bar
    }

    private fun refreshStrip() {
        val busy = voice != Voice.IDLE || statusText.isNotEmpty()
        statusView?.text = statusText
        statusView?.visibility = if (busy) View.VISIBLE else View.GONE
        toolbarBox?.visibility = if (!busy && toolbarOpen) View.VISIBLE else View.GONE
        stripBox?.visibility = if (!busy && !toolbarOpen) View.VISIBLE else View.GONE
        for (i in 0 until 3) sugViews.getOrNull(i)?.text = sugLabels.getOrNull(i) ?: ""
    }

    private fun backKey(weight: Float = 1.4f) =
        key("⌫", weight, true, kind = 1, touch = backspaceTouch()) { }

    // ---------- історія буфера обміну ----------

    private fun loadClipHistory() {
        clipHistory.clear()
        clipBlocked.clear()
        runCatching {
            val h = JSONArray(Prefs.str(this, "clipHist", "[]"))
            for (i in 0 until h.length()) clipHistory += h.getString(i)
            val b = JSONArray(Prefs.str(this, "clipBlocked", "[]"))
            for (i in 0 until b.length()) clipBlocked += b.getString(i)
        }
    }

    private fun saveClipHistory() {
        Prefs.prefs(this).edit()
            .putString("clipHist", JSONArray(clipHistory).toString())
            .putString("clipBlocked", JSONArray(clipBlocked).toString())
            .apply()
    }

    /** Додає поточний вміст буфера в історію. Повертає true, якщо історія змінилась. */
    private fun readClip(): Boolean {
        if (!Prefs.bool(this, "clipboard", true)) return false
        val clip = try { clipMgr?.primaryClip } catch (_: Exception) { null }
        if (clip == null || clip.itemCount == 0) return false
        val t = clip.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
        if (t.isEmpty() || t.length > 3000) return false
        if (clipHistory.firstOrNull() == t) return false
        if (t in clipBlocked) return false
        clipHistory.remove(t)
        clipHistory.add(0, t)
        while (clipHistory.size > CLIP_MAX) clipHistory.removeAt(clipHistory.size - 1)
        saveClipHistory()
        return true
    }

    private fun deleteClip(t: String) {
        clipHistory.remove(t)
        // якщо це ще й поточний вміст буфера, не додаємо його назад при наступному відкритті
        clipBlocked.remove(t)
        clipBlocked.add(0, t)
        while (clipBlocked.size > 30) clipBlocked.removeAt(clipBlocked.size - 1)
        saveClipHistory()
        render()
    }

    private fun clearClips() {
        clipBlocked.addAll(0, clipHistory)
        while (clipBlocked.size > 30) clipBlocked.removeAt(clipBlocked.size - 1)
        clipHistory.clear()
        saveClipHistory()
        render()
    }

    /** Смужка з усіма скопійованими текстами: торкніться тексту, щоб вставити, ✕ щоб видалити. */
    private fun clipRow(): View? {
        if (!Prefs.bool(this, "clipboard", true) || clipHistory.isEmpty()) return null
        val h = dp((keyH * 0.8f).toInt())
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun lp(w: Int) = LinearLayout.LayoutParams(w, h - dp(8)).apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }
        clipHistory.toList().forEach { t ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(pal.special, true)
                layoutParams = lp(-2)
            }
            chip.addView(TextView(this).apply {
                text = "📋 " + t.replace(Regex("\\s+"), " ").take(60)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(190)
                typeface = tf
                textSize = fontSp * 0.7f
                setTextColor(pal.text)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(4), 0)
                layoutParams = LinearLayout.LayoutParams(-2, -1)
                setOnClickListener { feedback(it, 2); commit(t); afterKey() }
            })
            chip.addView(TextView(this).apply {
                text = "✕"
                gravity = Gravity.CENTER
                textSize = fontSp * 0.7f
                setTextColor(Color.argb(180, Color.red(pal.text), Color.green(pal.text), Color.blue(pal.text)))
                layoutParams = LinearLayout.LayoutParams(dp(34), -1)
                setOnClickListener { feedback(it, 2); deleteClip(t) }
            })
            line.addView(chip)
        }
        if (clipHistory.size > 1) {
            line.addView(TextView(this).apply {
                text = "Очистити все"
                gravity = Gravity.CENTER
                textSize = fontSp * 0.65f
                setTextColor(pal.text)
                setPadding(dp(12), 0, dp(12), 0)
                background = rounded(pal.special, true)
                layoutParams = lp(-2)
                setOnClickListener { feedback(it, 2); clearClips() }
            })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(-1, h)
            addView(line)
        }
    }

    private fun numberRow() = row("1234567890".map { c ->
        key(c.toString(), heightFactor = 0.85f, kind = 0, preview = true, onDown = true) { typeKeyChar(c.toString()) }
    })

    private fun altsFor(c: String, digit: String?): List<String> {
        val out = ArrayList<String>()
        if (digit != null) out += digit
        ALT_EXTRA[c.lowercase()]?.let { out.addAll(it) }
        return out
    }

    private fun letters(rows: List<String>, withShift: Boolean) {
        rows.forEachIndexed { i, r ->
            val views = mutableListOf<View>()
            if (i == 2 && withShift) {
                val sv = key(
                    if (caps) "⇪" else "⇧", 1.4f, true,
                    bg = if (shift || caps) pal.accent else null
                ) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastShiftTap < 400) { caps = true; shift = true }
                    else if (caps) { caps = false; shift = false }
                    else shift = !shift
                    lastShiftTap = now
                    applyShiftState()
                }
                shiftView = sv
                views += sv
            }
            r.forEachIndexed { ci, ch ->
                val c = ch.toString()
                // цифри як підказки на літерах, якщо рядок цифр вимкнений (як у Gboard)
                val digit = if (withShift && !numRowOn && i == 0 && ci < 10) "1234567890"[ci].toString() else null
                val v = key(
                    if (withShift && (shift || caps)) c.uppercase() else c,
                    kind = 0, preview = true, onDown = true, hint = digit,
                    alts = if (withShift) altsFor(c, digit) else emptyList()
                ) { typeKeyChar(if (withShift && (shift || caps)) c.uppercase() else c) }
                if (withShift) letterViews += Pair(v, c)
                views += v
            }
            if (i == 2) views += backKey()
            root.addView(row(views))
        }
    }

    /** Велика/мала літера на клавішах без перемальовування всієї клавіатури. */
    private fun applyShiftState() {
        val up = shift || caps
        for ((v, c) in letterViews) v.text = if (up) c.uppercase() else c
        shiftView?.let {
            it.text = if (caps) "⇪" else "⇧"
            val f = if (up) pal.accent else pal.special
            it.fill = f
            it.background = keyBg(it, f, false)
            it.setTextColor(if (up) pal.enterText else pal.text)
        }
    }

    // вкладки панелей: емодзі і GIF, мікрофон у правому куті
    private fun panelTabs(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, dp(44))
            isMotionEventSplittingEnabled = true
        }
        fun tab(label: String, active: Boolean, f: () -> Unit) = key(
            label, 1f, true,
            bg = if (active) pal.enter else null,
            fg = if (active) pal.enterText else null,
            pill = true, heightFactor = 0.7f
        ) { f() }
        bar.addView(tab("😊", mode == Mode.EMOJI) { mode = Mode.EMOJI; render() })
        bar.addView(tab("GIF", mode == Mode.GIF) { openGif() })
        bar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 3f) })
        bar.addView(micKey())
        return bar
    }

    private fun emojiPanel() {
        val icons = EMOJI.keys.toList()
        val cols = 8
        val cell = (resources.displayMetrics.widthPixels - dp(6)) / cols
        val grid = GridLayout(this).apply { columnCount = cols }
        EMOJI[icons[emojiCat]]!!.forEach { e ->
            grid.addView(TextView(this).apply {
                text = e
                textSize = fontSp * 1.2f
                gravity = Gravity.CENTER
                layoutParams = GridLayout.LayoutParams().apply { width = cell; height = dp(keyH) }
                setOnClickListener { feedback(it, 2); commit(e); afterKey() }
            })
        }
        val sv = ScrollView(this).apply { addView(grid) }
        root.addView(sv, LinearLayout.LayoutParams(-1, dp(keyH * 4)))
        val bottom = mutableListOf<View>()
        bottom += key("ABC", 1.3f, true) { mode = letterMode; render() }
        icons.forEachIndexed { i, icon ->
            val active = i == emojiCat
            bottom += key(
                icon, 1f, true, bg = if (active) pal.enter else null,
                fg = if (active) pal.enterText else null, pill = active
            ) { emojiCat = i; render() }
        }
        bottom += backKey()
        root.addView(row(bottom))
    }

    private fun enterLabel(): String {
        val ei = currentInputEditorInfo ?: return "↵"
        if ((ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return "↵"
        return when (ei.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEARCH -> "🔍"
            EditorInfo.IME_ACTION_SEND -> "➤"
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT -> "→"
            EditorInfo.IME_ACTION_DONE -> "✓"
            else -> "↵"
        }
    }

    /**
     * Пробіл у режимі «мова свайпом»: проведення пальцем убік перемикає мову, звичайний дотик
     * вводить пробіл (при відпусканні, щоб не вводити зайвий пробіл під час свайпу).
     */
    private fun spaceTouch() = View.OnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                spaceDownX = e.rawX
                spaceSwiped = false
                pressVisual(v, true)
                feedback(v, 2)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!spaceSwiped && abs(e.rawX - spaceDownX) > dp(48)) {
                    spaceSwiped = true
                    pressVisual(v, false)
                    if (hapticOn) buzz(25)
                    switchLanguage()
                }
            }
            MotionEvent.ACTION_UP -> {
                pressVisual(v, false)
                if (!spaceSwiped) typeKeyChar(" ")
            }
            MotionEvent.ACTION_CANCEL -> pressVisual(v, false)
        }
        true
    }

    private fun switchLanguage() {
        letterMode = if (letterMode == Mode.UK) Mode.EN else Mode.UK
        mode = letterMode
        render()
    }

    private fun bottomRow(): LinearLayout {
        val inLetters = mode == Mode.UK || mode == Mode.EN
        val v = mutableListOf<View>()
        v += key(if (inLetters) "?123" else "ABC", 1.3f, true) {
            mode = if (inLetters) Mode.SYM else letterMode
            render()
        }
        val swipe = swipeLang
        if (!swipe) v += key("🌐", 1f, true) { switchLanguage() }
        v += key("😊", if (swipe) 1.5f else 1f, true) { mode = Mode.EMOJI; render() }
        v += key(",", if (swipe) 1.3f else 0.8f, kind = 0, preview = true, onDown = true) { typeKeyChar(",") }
        val langName = if (letterMode == Mode.UK) "Українська" else "English"
        val spaceKey = if (swipe) {
            key("◂  $langName  ▸", 3.5f, touch = spaceTouch()) { }
        } else {
            key(
                langName, 3.5f, onDown = true,
                onLong = {
                    // довге натискання пробілу перемикає мову; прибираємо щойно введений пробіл
                    currentInputConnection?.deleteSurroundingText(1, 0)
                    switchLanguage()
                }
            ) { typeKeyChar(" ") }
        }
        v += spaceKey.also {
            it.textSize = fontSp * 0.7f
            it.setTextColor(Color.argb(170, Color.red(pal.text), Color.green(pal.text), Color.blue(pal.text)))
        }
        v += key(".", 0.8f, kind = 0, preview = true, onDown = true, alts = PUNCT) { typeKeyChar(".") }
        if (mode == Mode.UK) v += key("'", 0.8f, kind = 0, preview = true, onDown = true) { typeKeyChar("'") }
        v += key(enterLabel(), 1.3f, bg = pal.enter, fg = pal.enterText, pill = true) { enter() }
        return row(v)
    }

    // ---------- введення тексту ----------

    private fun raw(s: String) { currentInputConnection?.commitText(s, 1) }

    private fun commit(s: String) { undo = null; composingActive = false; wordBuf.setLength(0); raw(s) }

    private fun typeKeyChar(c: String) {
        if (gifSearching) { gifTypeChar(c); return }
        if (c[0].isLetterOrDigit() || c == "'") typeChar(c) else typeDelimiter(c)
    }

    private fun typeChar(c: String) {
        undo = null
        if (c[0].isLetter() || c == "'") wordBuf.append(c) else wordBuf.setLength(0)
        raw(c)
        afterKey(true)
    }

    private fun typeDelimiter(d: String) {
        val toLearn = collectLearn()
        val fix = autocorrect()
        if (fix == null) toLearn?.let { mem.add(it) }
        wordBuf.setLength(0)
        raw(d)
        undo = fix?.let { Triple(it.first, it.second, d) }
        afterKey()
        if (aiAuto && d.length == 1 && AI_ENDS.indexOf(d[0]) >= 0) aiFix(false)
    }

    /** Один дотик: видалити символ (або скасувати автовиправлення). */
    private fun backspace() {
        if (gifSearching) { gifQuery = gifQuery.dropLast(1); onGifQueryChanged(); return }
        val ic = currentInputConnection ?: return
        val u = undo
        if (u != null) {
            undo = null
            ic.deleteSurroundingText(u.second.length + u.third.length, 0)
            ic.commitText(u.first, 1)
            // слово запам'ятаємо, лише якщо користувач наполягатиме (набере його ще раз і поставить пробіл)
            revertedWord = u.first
            wordBuf.setLength(0)
            wordBuf.append(u.first)
            afterKey()
            return
        }
        if (!ic.getSelectedText(0).isNullOrEmpty()) ic.commitText("", 1)
        else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        if (wordBuf.isNotEmpty()) wordBuf.setLength(wordBuf.length - 1)
        afterKey()
    }

    /** Утримання: видалення по одному слову. Повертає false, якщо видаляти вже нічого. */
    private fun deleteWord(): Boolean {
        if (gifSearching) {
            if (gifQuery.isEmpty()) return false
            gifQuery = gifQuery.trimEnd().substringBeforeLast(' ', "")
            onGifQueryChanged()
            return true
        }
        val ic = currentInputConnection ?: return false
        undo = null
        wordBuf.setLength(0)
        if (!ic.getSelectedText(0).isNullOrEmpty()) { ic.commitText("", 1); afterKey(); return true }
        val before = ic.getTextBeforeCursor(120, 0)?.toString() ?: return false
        if (before.isEmpty()) return false
        var i = before.length
        while (i > 0 && before[i - 1].isWhitespace()) i--
        if (i > 0) {
            if (before[i - 1].isLetterOrDigit() || before[i - 1] == '\'') {
                while (i > 0 && (before[i - 1].isLetterOrDigit() || before[i - 1] == '\'')) i--
            } else {
                i -= if (i >= 2 && before[i - 1].isLowSurrogate()) 2 else 1
            }
        }
        ic.deleteSurroundingText(before.length - i, 0)
        afterKey()
        return true
    }

    /** Подвійний дотик і утримання: видалити весь текст у полі. */
    private fun clearAll() {
        if (gifSearching) { gifQuery = ""; onGifQueryChanged(); return }
        val ic = currentInputConnection ?: return
        undo = null
        wordBuf.setLength(0)
        val b = ic.getTextBeforeCursor(100000, 0)?.length ?: 0
        val a = ic.getTextAfterCursor(100000, 0)?.length ?: 0
        ic.deleteSurroundingText(b, a)
        afterKey()
    }

    private fun stopBackRepeat() {
        holdTask?.let { ui.removeCallbacks(it) }
        holdTask = null
        repeatTask?.let { ui.removeCallbacks(it) }
        repeatTask = null
        backHeld = false
    }

    private fun backspaceTouch() = View.OnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopBackRepeat()
                backHeld = true
                pressVisual(v, true)
                feedback(v, 1)
                val now = SystemClock.uptimeMillis()
                val dbl = now - lastBackUp < 350
                backDownAt = now
                backspace()
                val hold = Runnable {
                    if (!backHeld) return@Runnable
                    if (hapticOn) buzz(35)
                    if (dbl) {
                        clearAll()
                    } else {
                        val r = object : Runnable {
                            override fun run() {
                                // кнопка зникла або відпущена: зупиняємось
                                if (!backHeld || !v.isAttachedToWindow) { repeatTask = null; return }
                                // дійшли до початку тексту: зупиняємось, без звуку
                                if (!deleteWord()) { repeatTask = null; return }
                                if (soundOn) sounds.play(1, soundVol)
                                ui.postDelayed(this, 170)
                            }
                        }
                        repeatTask = r
                        r.run()
                    }
                }
                holdTask = hold
                ui.postDelayed(hold, 450)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressVisual(v, false)
                stopBackRepeat()
                val now = SystemClock.uptimeMillis()
                lastBackUp = if (e.actionMasked == MotionEvent.ACTION_UP && now - backDownAt < 450) now else 0L
                if (renderPending) { renderPending = false; render() }
            }
        }
        true
    }

    private fun enter() {
        if (gifSearching) { gifSearching = false; runGifSearch(gifQuery); render(); return }
        if (aiAuto) aiFix(false)
        val toLearn = collectLearn()
        if (autocorrect() == null) toLearn?.let { mem.add(it) }
        undo = null
        val ei = currentInputEditorInfo
        val action = (ei?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noEnterAction = ei != null && (ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (noEnterAction || action == EditorInfo.IME_ACTION_NONE ||
            action == EditorInfo.IME_ACTION_UNSPECIFIED
        ) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        else currentInputConnection?.performEditorAction(action)
        afterKey()
    }

    // ---------- велика літера, підказки, автовиправлення ----------

    private fun autoCapOn() = autoCapPref && (mode == Mode.UK || mode == Mode.EN)

    private fun needCap(): Boolean {
        val before = currentInputConnection?.getTextBeforeCursor(3, 0)?.toString() ?: return false
        return before.isEmpty() || before.endsWith("\n") || SENT_END.containsMatchIn(before)
    }

    /**
     * typedLetter: щойно набрали літеру/цифру. Тоді велика літера вже не потрібна, і
     * запит до поля вводу не робимо (це найповільніша частина). Підказки оновлюються
     * через 60 мс після останнього натискання, тож швидкий друк їх не гальмує.
     */
    private fun afterKey(typedLetter: Boolean = false) {
        if (!caps) {
            val want = if (typedLetter || !autoCapOn()) false else needCap()
            if (want != shift) { shift = want; applyShiftState() }
        }
        scheduleRefresh()
    }

    private fun scheduleRefresh() {
        ui.removeCallbacks(refreshTask)
        ui.postDelayed(refreshTask, 60)
    }

    private fun dict(): Dict? = when (mode) { Mode.UK -> dictUk; Mode.EN -> dictEn; else -> null }

    private fun norm(s: String) = s.replace('’', '\'').replace('ʼ', '\'')

    private fun currentWordRaw(): String {
        val before = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString()
        // деякі редактори не віддають текст перед курсором: тоді беремо те, що набрали самі
        if (before.isNullOrEmpty()) return wordBuf.toString()
        var i = before.length
        while (i > 0 && (before[i - 1].isLetter() || before[i - 1] == '\'' ||
                    before[i - 1] == '’' || before[i - 1] == 'ʼ')) i--
        return before.substring(i)
    }

    private fun adj(): (Char, Char) -> Boolean {
        val m = if (mode == Mode.UK) ADJ_UK else ADJ_EN
        return { a, b -> m[a]?.contains(b) == true }
    }

    private fun updateSuggestions() {
        if (!::root.isInitialized) return
        suggestions = emptyList()
        sugLabels = emptyList()
        val d = dict()
        if (suggestOn && d != null) {
            val rawWord = currentWordRaw()
            val w = rawWord.trimStart('\'', '’', 'ʼ')
            val tok = currentTokenRaw()
            val mine = ArrayList<String>()
            if (Prefs.bool(this, "userMem", true)) {
                if ('@' in tok || tok.length >= 2) mine += mem.match(tok, 2, emailsOnly = '@' in tok || w.isEmpty())
                if (w.isNotEmpty() && tok == rawWord) mine += mem.match(w, 3).filter { it !in mine }
            }
            if (w.isEmpty() && mine.isNotEmpty()) {
                suggestions = mine.take(3)
                sugLabels = suggestions
            }
            if (w.isNotEmpty()) {
                val lower = norm(w).lowercase()
                val cap = w.first().isUpperCase()
                fun fit(s: String) = if (cap) s.replaceFirstChar { it.uppercase() } else s
                val actual = ArrayList<String>()
                val labels = ArrayList<String>()
                actual += rawWord
                if (!d.known(lower) && lower.length >= 2) {
                    // як у Gboard: що надруковано (в лапках), найімовірніше виправлення, ще варіант
                    labels += "“$rawWord”"
                    d.corrections(lower, 3, adj()).forEach { actual += fit(it.word); labels += fit(it.word) }
                } else {
                    labels += rawWord
                }
                mine.take(2).forEach { m ->
                    val at = minOf(1, actual.size)
                    if (m !in actual) { actual.add(at, m); labels.add(minOf(at, labels.size), m) }
                }
                if (actual.size < 3) {
                    d.complete(lower, 3).forEach {
                        val f = fit(it)
                        if (f !in actual) { actual += f; labels += f }
                    }
                }
                suggestions = actual.take(3)
                sugLabels = labels.take(3)
            }
        }
        refreshStrip()
    }

    private fun onSuggestionTap(i: Int) {
        val s = suggestions.getOrNull(i) ?: return
        val ic = currentInputConnection ?: return
        val tok = currentTokenRaw()
        val rawWord = currentWordRaw()
        val del = if (tok.length > rawWord.length && s.lowercase().startsWith(tok.lowercase())) tok.length else rawWord.length
        ic.deleteSurroundingText(del, 0)
        ic.commitText("$s ", 1)
        undo = null
        wordBuf.setLength(0)
        afterKey()
    }

    /**
     * Автовиправлення: сусідня клавіша, перестановка літер, пропущена/зайва літера,
     * а також недописане поширене слово («приві» → «привіт»).
     * Слова з великої літери виправляємо лише на початку речення, щоб не псувати імена.
     */
    private fun autocorrect(): Pair<String, String>? {
        if (!autocorrectOn) return null
        val d = dict() ?: return null
        val rawWord = currentWordRaw()
        val rv = revertedWord
        if (rv != null) {
            revertedWord = null
            if (rawWord == rv) { learn(rawWord); return null }   // користувач наполягає на цьому слові
        }
        if (rawWord.length < 3 || rawWord[0] == '\'') return null
        val lowerWord = rawWord.lowercase()
        val capitalized = rawWord != lowerWord
        if (capitalized) {
            // КАПС або велика літера всередині речення: це, найімовірніше, ім'я чи абревіатура
            if (rawWord.drop(1) != lowerWord.drop(1) || !atSentenceStart(rawWord)) return null
        }
        val w = norm(lowerWord)
        if (d.known(w)) return null
        val edit1 = d.corrections(w, 1, adj()).firstOrNull()
        val best = edit1?.takeIf { it.cost <= 1.0f || (it.cost <= 1.3f && d.rankOf(it.word) < 4000) }?.word
            ?: d.complete(w, 5).firstOrNull { it.length <= w.length + 2 && d.rankOf(it) < 8000 }
            ?: (if (w.length >= 5) d.fuzzy(w, adj(), 1.9f)?.takeIf { d.rankOf(it.word) < 12000 }?.word else null)
            ?: return null
        val fixed = if (capitalized) best.replaceFirstChar { it.uppercase() } else best
        val ic = currentInputConnection ?: return null
        ic.deleteSurroundingText(rawWord.length, 0)
        ic.commitText(fixed, 1)
        return rawWord to fixed
    }

    private fun learnAllowed(): Boolean {
        if (!Prefs.bool(this, "userMem", true)) return false
        val ei = currentInputEditorInfo ?: return false
        if ((ei.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) return false
        if ((ei.inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        val v = ei.inputType and InputType.TYPE_MASK_VARIATION
        return v != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
                v != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
                v != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
    }

    /** Що запам'ятати перед роздільником: пошту (весь шматок до пробілу) або незнайоме слово/ім'я. */
    private fun collectLearn(): String? {
        if (!learnAllowed()) return null
        val tok = currentTokenRaw().trimEnd('.', ',', ';', ':', '!', '?')
        if (EMAIL_RE.matches(tok)) return tok
        val d = dict() ?: return null
        val raw = currentWordRaw()
        if (raw.length < 3 || raw[0] == '\'' || tok != raw) return null
        if (raw.any { !it.isLetter() && it != '\'' && it != '’' && it != 'ʼ' }) return null
        val lower = norm(raw).lowercase()
        return if (!d.known(lower)) norm(raw) else null
    }

    /** Шматок тексту перед курсором до останнього пробілу. */
    private fun currentTokenRaw(): String {
        val before = currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: return ""
        var i = before.length
        while (i > 0 && !before[i - 1].isWhitespace()) i--
        return before.substring(i)
    }

    private fun atSentenceStart(word: String): Boolean {
        val before = currentInputConnection?.getTextBeforeCursor(word.length + 4, 0)?.toString() ?: return false
        if (before.length < word.length) return false
        val p = before.substring(0, before.length - word.length)
        return p.isEmpty() || p.endsWith("\n") || SENT_END_BEFORE.containsMatchIn(p)
    }

    private fun learn(word: String) {
        val w = norm(word).lowercase()
        if (w.length < 2) return
        learned.add(w)
        Prefs.prefs(this).edit().putStringSet("learned", HashSet(learned)).apply()
        pushUserWords()
    }

    // ---------- ШІ-виправлення (Gemini) ----------

    private fun aiEngine() = Prefs.str(this, "aiEngine", "gemini")

    private fun aiKey() = if (aiEngine() == "claude") Prefs.str(this, "claudeKey", "").trim() else geminiKey()

    private fun aiAllowed(): Boolean {
        if (!Prefs.bool(this, "ai", true) || aiKey().isEmpty() || !isOnline()) return false
        val ei = currentInputEditorInfo ?: return false
        // не надсилаємо паролі, пошту, адреси, числа і текст з режиму інкогніто
        if ((ei.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) return false
        val cls = ei.inputType and InputType.TYPE_MASK_CLASS
        if (cls != InputType.TYPE_CLASS_TEXT) return false
        val v = ei.inputType and InputType.TYPE_MASK_VARIATION
        return v != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
                v != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
                v != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD &&
                v != InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS &&
                v != InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS &&
                v != InputType.TYPE_TEXT_VARIATION_URI
    }

    /** manual=true: виправити абзац перед курсором; інакше лише щойно завершене речення. */
    private fun aiFix(manual: Boolean) {
        if (!aiAllowed()) {
            if (manual) flash("ШІ-виправлення недоступне: потрібні ключ API та інтернет")
            return
        }
        if (voice != Voice.IDLE || composingActive) return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(700, 0)?.toString() ?: return
        val t = before.trimEnd()
        if (t.isEmpty()) return
        val frag: String
        val ctx: String
        if (manual) {
            frag = t.substring(t.lastIndexOf('\n') + 1).takeLast(600)
            ctx = ""
        } else {
            val core = if (AI_ENDS.indexOf(t.last()) >= 0) t.dropLast(1) else t
            var start = maxOf(
                core.lastIndexOf('.'), core.lastIndexOf('!'), core.lastIndexOf('?'),
                core.lastIndexOf('…'), core.lastIndexOf('\n')
            ) + 1
            while (start < t.length && t[start].isWhitespace()) start++
            frag = t.substring(start)
            ctx = t.substring(0, start).takeLast(200)
        }
        if (frag.length < (if (manual) 2 else 8) || frag.length > 600) return
        if (!manual && frag == lastAiSent) return
        lastAiSent = frag

        val req = ExtractedTextRequest().apply { hintMaxChars = 4000 }
        val et = ic.getExtractedText(req, 0)
        val cursorAbs = if (et != null) et.startOffset + et.selectionStart else -1
        val startAbs = if (cursorAbs >= 0) cursorAbs - (before.length - t.length) - frag.length else -1

        val key = aiKey()
        val claude = aiEngine() == "claude"
        val model = if (claude) Prefs.str(this, "claudeModel", "claude-haiku-5-5")
        else Prefs.str(this, "aiModel", "gemini-3.5-flash-lite")
        val wide = Prefs.str(this, "aiMode", "minimal") == "wide"
        if (manual) flash("✨ Виправляю…", 3000)
        aiPool.execute {
            val fixed = if (claude) ClaudeText.correct(key, model, ctx, frag, wide)
            else GeminiText.correct(key, model, ctx, frag, wide)
            ui.post { applyAi(frag, fixed, startAbs, manual) }
        }
    }

    private fun applyAi(orig: String, fixed: String?, startAbs: Int, manual: Boolean) {
        if (fixed == null) {
            if (manual) flash("Не вдалося виправити: немає зв'язку або невірний ключ")
            return
        }
        if (fixed == orig) {
            if (manual) flash("✨ Помилок не знайдено")
            return
        }
        // страховка: виправлення не повинно бути «відповіддю» чи сильно іншим текстом
        if (fixed.length > orig.length * 1.6 + 10 || fixed.length < orig.length * 0.5) return
        val at = replaceRegion(startAbs, orig, fixed)
        if (at != null) {
            aiUndo = Triple(at, orig, fixed)
            undo = null
            flash("✨ Виправлено. Торкніться, щоб повернути", 3500)
        } else if (manual) flash("Текст змінився, виправлення не застосовано")
    }

    private fun undoAi() {
        val u = aiUndo ?: return
        aiUndo = null
        if (replaceRegion(u.first, u.third, u.second) != null) flash("Повернуто", 1500)
        else flash("Текст змінився, повернути не вдалося")
    }

    /**
     * Замінює old на new у полі вводу, не рухаючи курсор. Місце шукається поблизу startAbs,
     * бо текст міг трохи змінитися. Якщо редактор не віддає текст, діє лише коли old стоїть
     * безпосередньо перед курсором. Повертає початок замінного фрагмента або null.
     */
    private fun replaceRegion(startAbs: Int, old: String, new: String): Int? {
        val ic = currentInputConnection ?: return null
        val et = ic.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 4000 }, 0)
        val txt = et?.text?.toString()
        if (et != null && txt != null && startAbs >= 0) {
            val expected = startAbs - et.startOffset
            val idx = txt.indexOf(old, (expected - 200).coerceAtLeast(0))
            if (idx < 0 || idx > expected + 200) return null
            val abs = et.startOffset + idx
            val cursor = et.startOffset + et.selectionStart
            ic.beginBatchEdit()
            ic.setComposingRegion(abs, abs + old.length)
            ic.commitText(new, 1)
            if (cursor >= abs + old.length) {
                val c = cursor + (new.length - old.length)
                ic.setSelection(c, c)
            }
            ic.endBatchEdit()
            return abs
        }
        val before = ic.getTextBeforeCursor(old.length, 0)?.toString()
        if (before == old) {
            ic.deleteSurroundingText(old.length, 0)
            ic.commitText(new, 1)
            return -1
        }
        return null
    }

    // ---------- довге натискання: додаткові символи ----------

    private fun showAlt(anchor: View, items: List<String>) {
        val bar = altBar ?: return
        bar.removeAllViews()
        val cell = dp(40)
        val h = dp(keyH) + dp(8)
        bar.background = GradientDrawable().apply {
            setColor(pal.key)
            cornerRadius = dp(radius + 4).toFloat()
            setStroke(dp(1), pal.special)
        }
        items.forEach { t ->
            bar.addView(TextView(this).apply {
                text = t
                gravity = Gravity.CENTER
                typeface = tf
                textSize = fontSp * 1.1f
                setTextColor(pal.text)
                layoutParams = LinearLayout.LayoutParams(cell, h)
            })
        }
        val w = cell * items.size
        val lp = bar.layoutParams as FrameLayout.LayoutParams
        lp.width = w
        lp.height = h
        bar.layoutParams = lp
        val a = IntArray(2)
        val s = IntArray(2)
        val sc = IntArray(2)
        anchor.getLocationInWindow(a)
        shell.getLocationInWindow(s)
        shell.getLocationOnScreen(sc)
        val maxX = (shell.width - w).coerceAtLeast(0)
        val x = (a[0] - s[0] + anchor.width / 2 - cell / 2).coerceIn(0, maxX)
        val y = maxOf(0, a[1] - s[1] - h - dp(2) + dp(gap))
        bar.translationX = x.toFloat()
        bar.translationY = y.toFloat()
        altLeftScreen = sc[0] + x
        altCell = cell
        altItems = items
        altSel = 0
        highlightAlt()
        bar.visibility = View.VISIBLE
    }

    private fun highlightAlt() {
        val bar = altBar ?: return
        for (i in 0 until bar.childCount) {
            val t = bar.getChildAt(i) as TextView
            if (i == altSel) { t.background = rounded(pal.accent); t.setTextColor(pal.enterText) }
            else { t.background = null; t.setTextColor(pal.text) }
        }
    }

    private fun moveAlt(rawX: Float) {
        if (altItems.isEmpty()) return
        val idx = ((rawX - altLeftScreen) / altCell).toInt().coerceIn(0, altItems.size - 1)
        if (idx != altSel) { altSel = idx; highlightAlt() }
    }

    private fun hideAlt() { altBar?.visibility = View.INVISIBLE }

    /** Літеру вже введено при дотику; довге натискання замінює її вибраним символом. */
    private fun replaceLast(s: String) {
        val ic = currentInputConnection ?: return
        undo = null
        wordBuf.setLength(0)
        ic.deleteSurroundingText(1, 0)
        raw(s)
        afterKey(true)
    }

    // ---------- GIF (Giphy) ----------

    private fun giphyKey() = Prefs.str(this, "giphyKey", "").trim()

    private fun openGif() {
        mode = Mode.GIF
        gifSearching = false
        gifQuery = ""
        toolbarOpen = false
        loadGifs(null)
        render()
    }

    private fun gifTypeChar(c: String) {
        if (gifQuery.length < 60) gifQuery += c
        onGifQueryChanged()
    }

    private fun refreshGifQuery() {
        gifQueryView?.text = if (gifQuery.isEmpty() && !gifSearching) "🔍  Пошук GIF"
        else "🔍  " + gifQuery + if (gifSearching) "▏" else ""
    }

    private fun onGifQueryChanged() {
        refreshGifQuery()
        ui.removeCallbacks(gifSearchTask)
        ui.postDelayed(gifSearchTask, 500)
    }

    private fun runGifSearch(q: String) {
        loadGifs(q.trim().lowercase().ifEmpty { null })
        fillGifResults()
    }

    private fun loadGifs(q: String?) {
        val key = giphyKey()
        val token = ++gifToken
        gifs = emptyList()
        if (key.isEmpty()) { gifStatus = ""; return }
        gifStatus = "Завантаження…"
        gifPool.execute {
            val list = runCatching {
                val url = if (q.isNullOrBlank()) GifApi.trendingUrl(key) else GifApi.searchUrl(key, q)
                GifApi.parse(GifApi.get(url))
            }.getOrNull()
            ui.post {
                if (token == gifToken) {
                    gifs = list ?: emptyList()
                    gifStatus = when {
                        list == null -> "Немає зв'язку з Giphy або невірний ключ"
                        list.isEmpty() -> "Нічого не знайдено"
                        else -> ""
                    }
                    fillGifResults()
                }
            }
        }
    }

    private fun msgView(text: String) = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 14f
        setTextColor(pal.text)
        layoutParams = FrameLayout.LayoutParams(-1, -1)
        if (giphyKey().isEmpty()) setOnClickListener { openApp() }
    }

    private fun fillGifResults() {
        val box = gifBox ?: return
        box.removeAllViews()
        if (giphyKey().isEmpty()) {
            box.addView(msgView("Додайте ключ Giphy в налаштуваннях (торкніться тут)"))
            return
        }
        if (gifs.isEmpty()) {
            box.addView(msgView(gifStatus.ifEmpty { "Нічого не знайдено" }))
            return
        }
        val rows = if (gifSearching) 1 else 2
        val totalH = if (gifSearching) dp(keyH * 2) else dp(keyH * 3)
        val cellH = totalH / rows - dp(4)
        val cellW = (cellH * 1.25f).toInt()
        val grid = GridLayout(this).apply {
            rowCount = rows
            orientation = GridLayout.VERTICAL
        }
        gifs.forEach { g ->
            val iv = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(pal.special)
                layoutParams = GridLayout.LayoutParams().apply {
                    width = cellW
                    height = cellH
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
                setOnClickListener { feedback(it, 2); sendGif(g) }
            }
            loadPreview(iv, g.preview)
            grid.addView(iv)
        }
        val hs = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(grid)
        }
        box.addView(hs, FrameLayout.LayoutParams(-1, -1))
    }

    private fun loadPreview(iv: ImageView, url: String) {
        iv.tag = url
        val cached = gifCache.get(url)
        if (cached != null) { iv.setImageBitmap(cached); return }
        gifPool.execute {
            val bmp = runCatching {
                val b = GifApi.get(url)
                BitmapFactory.decodeByteArray(b, 0, b.size)
            }.getOrNull()
            if (bmp != null) {
                gifCache.put(url, bmp)
                ui.post { if (iv.tag == url) iv.setImageBitmap(bmp) }
            }
        }
    }

    private fun gifChips(): HorizontalScrollView {
        val hs = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(-1, dp(40))
        }
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        GIF_CATS.forEach { (label, q) ->
            line.addView(TextView(this).apply {
                text = label
                textSize = 14f
                typeface = tf
                gravity = Gravity.CENTER
                setTextColor(pal.text)
                setPadding(dp(14), 0, dp(14), 0)
                background = rounded(pal.special, true)
                layoutParams = LinearLayout.LayoutParams(-2, dp(32)).apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }
                setOnClickListener {
                    feedback(it, 2)
                    gifQuery = if (q.isEmpty()) "" else label
                    loadGifs(q.ifEmpty { null })
                    fillGifResults()
                    refreshGifQuery()
                }
            })
        }
        hs.addView(line)
        return hs
    }

    private fun gifPanel() {
        val q = TextView(this).apply {
            textSize = 16f
            typeface = tf
            setTextColor(pal.text)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            background = rounded(pal.key, true)
            layoutParams = LinearLayout.LayoutParams(-1, dp(40)).apply { setMargins(dp(4), dp(2), dp(4), dp(4)) }
            setOnClickListener { gifSearching = true; render() }
        }
        gifQueryView = q
        refreshGifQuery()
        root.addView(q)

        val box = FrameLayout(this)
        gifBox = box
        val h = if (gifSearching) dp(keyH * 2) else dp(keyH * 3)
        root.addView(box, LinearLayout.LayoutParams(-1, h))
        fillGifResults()

        if (gifSearching) {
            letters(if (letterMode == Mode.UK) UK_ROWS else EN_ROWS, true)
            root.addView(row(listOf(
                key("GIF", 1.3f, true) { gifSearching = false; render() },
                key("пробіл", 4f, onDown = true) { typeKeyChar(" ") },
                key("🔍", 1.3f, bg = pal.enter, fg = pal.enterText, pill = true) { enter() }
            )))
        } else {
            root.addView(gifChips())
            val bottom = mutableListOf<View>()
            bottom += key("ABC", 1.3f, true) { mode = letterMode; render() }
            bottom += TextView(this).apply {
                text = "Powered by GIPHY"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.argb(170, Color.red(pal.text), Color.green(pal.text), Color.blue(pal.text)))
                layoutParams = LinearLayout.LayoutParams(0, dp(keyH), 3f)
            }
            bottom += backKey()
            root.addView(row(bottom))
        }
    }

    /** Вставка GIF: якщо застосунок приймає зображення з клавіатури, надсилаємо файл, інакше посилання. */
    private fun sendGif(g: Gif) {
        val info = currentInputEditorInfo
        val types: Array<String> = if (info != null) EditorInfoCompat.getContentMimeTypes(info) else emptyArray<String>()
        val supported = types.any { ClipDescription.compareMimeTypes("image/gif", it) }
        if (!supported) {
            commit(g.page + " ")
            flash("Застосунок не приймає GIF з клавіатури, вставлено посилання")
            return
        }
        flash("Додаю GIF…")
        gifPool.execute {
            val f = runCatching {
                val dir = File(cacheDir, "gifs").apply { mkdirs() }
                dir.listFiles()?.sortedBy { it.lastModified() }?.dropLast(30)?.forEach { it.delete() }
                val file = File(dir, g.id + ".gif")
                if (!file.exists()) file.writeBytes(GifApi.get(g.url))
                file
            }.getOrNull()
            ui.post {
                val ic = currentInputConnection
                val ei = currentInputEditorInfo
                if (f == null || ic == null || ei == null) {
                    commit(g.page + " ")
                    return@post
                }
                val uri: Uri = FileProvider.getUriForFile(this, "$packageName.gifs", f)
                val content = InputContentInfoCompat(uri, ClipDescription("GIF", arrayOf("image/gif")), Uri.parse(g.page))
                val ok = InputConnectionCompat.commitContent(
                    ic, ei, content, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null
                )
                if (!ok) commit(g.page + " ")
                statusText = ""
                refreshStrip()
            }
        }
    }

    // ---------- голосовий ввід ----------

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun onMic() {
        when (voice) {
            Voice.BUSY -> {}
            Voice.RECORDING -> finishRecording()
            Voice.IDLE -> startRecording()
        }
    }

    private fun startRecording() {
        if (useOnline()) startOnline() else startOffline()
    }

    private fun startOffline() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Надайте доступ до мікрофона в застосунку «ШІ Клавіатура»")
            openApp(); return
        }
        if (!Prefs.modelFile(this).exists()) {
            toast("Спершу завантажте модель розпізнавання")
            openApp(); return
        }
        vocabCache = Vocabulary(Prefs.vocab(this))
        tail = ""
        segSeq = 0
        lastPartialLen = 0
        partialBusy = false
        composingActive = false
        recorder.buffering = true
        recorder.onPcm = null
        recorder.live = Prefs.bool(this, "live", true)
        recorder.onChunk = { seg ->
            ui.post { segSeq++; lastPartialLen = 0; submit(seg) }
        }
        recorder.onLimit = { ui.post { if (voice == Voice.RECORDING) finishRecording() } }
        if (!recorder.start()) {
            statusText = "Не вдалося запустити мікрофон"
            refreshStrip(); return
        }
        voice = Voice.RECORDING
        statusText = "Говоріть… (офлайн) натисніть ⏹, коли закінчите"
        render()
        if (recorder.live && partialsOn) ui.postDelayed(partialTick, 900)
    }

    private fun finishRecording() {
        if (onlineActive) {
            // зупиняємо мікрофон і просимо Gemini віддати останній текст
            onlineActive = false
            recorder.stop()
            gemini?.endStream()
            voice = Voice.BUSY
            statusText = "Завершую…"
            render()
            ui.postDelayed(finishOnlineTask, 2500)
            return
        }
        ui.removeCallbacks(partialTick)
        val rest = recorder.stop()
        voice = Voice.IDLE
        statusText = ""
        if (rest.size >= 6400) {
            submit(rest)   // submit сам покаже «Розпізнаю…» і замінить проміжний текст остаточним
        } else {
            if (composingActive && pending == 0) {
                currentInputConnection?.finishComposingText()
                composingActive = false
            }
            if (pending > 0) { voice = Voice.BUSY; statusText = "Розпізнаю…" }
            render()
        }
    }

    /** Проміжне розпізнавання: показуємо чернетку фрази, поки людина ще говорить. */
    private val partialTick = object : Runnable {
        override fun run() {
            if (voice != Voice.RECORDING) return
            if (!partialBusy && pending == 0) {
                val snap = recorder.snapshot()
                if (snap.size >= 12000 && snap.size - lastPartialLen >= 6000) submitPartial(snap)
            }
            ui.postDelayed(this, 600)
        }
    }

    private fun submitPartial(audio: FloatArray) {
        partialBusy = true
        lastPartialLen = audio.size
        val seq = segSeq
        val model = Prefs.modelFile(this)
        val lang = Prefs.language(this)
        val speed = Prefs.speed(this).let { if (it == "accurate") "balanced" else it }
        val vocab = vocabCache
        worker.execute {
            val result = runCatching {
                if (rms(audio) < 0.004f) ""
                else {
                    engine.ensureLoaded(model)
                    val prompt = (vocab.prompt(lang) + " " + tail.takeLast(150)).trim()
                    vocab.apply(engine.transcribe(audio, lang, prompt, speed))
                }
            }
            ui.post {
                partialBusy = false
                val t = result.getOrNull()
                if (t != null && t.isNotBlank() && !isPhantom(t) &&
                    voice == Voice.RECORDING && seq == segSeq && pending == 0
                ) {
                    currentInputConnection?.setComposingText(t, 1)
                    composingActive = true
                }
            }
        }
    }

    /** Остаточне розпізнавання фрази. Фрази обробляються по черзі, текст вставляється по порядку. */
    private fun submit(audio: FloatArray) {
        if (audio.size < 6400) return
        pending++
        if (voice == Voice.IDLE) { voice = Voice.BUSY; statusText = "Розпізнаю…"; render() }
        val model = Prefs.modelFile(this)
        val lang = Prefs.language(this)
        val speed = Prefs.speed(this)
        val vocab = vocabCache

        worker.execute {
            val result = runCatching {
                if (rms(audio) < 0.004f) ""
                else {
                    engine.ensureLoaded(model)
                    // попередній текст як контекст підвищує точність і узгодженість
                    val prompt = (vocab.prompt(lang) + " " + tail.takeLast(150)).trim()
                    val t = vocab.apply(engine.transcribe(audio, lang, prompt, speed))
                    if (isPhantom(t)) "" else { tail = (tail + " " + t).takeLast(300); t }
                }
            }
            ui.post {
                pending--
                result.onSuccess { t ->
                    if (t.isNotBlank()) { commit("$t "); afterKey() }
                    else if (composingActive) { raw(""); composingActive = false }
                }.onFailure {
                    statusText = "Помилка: ${it.message}"
                    if (composingActive) { currentInputConnection?.finishComposingText(); composingActive = false }
                }
                if (pending == 0 && voice == Voice.BUSY) {
                    voice = Voice.IDLE
                    if (result.isSuccess) statusText = ""
                    render()
                } else refreshStrip()
            }
        }
    }

    // ---------- онлайн-розпізнавання (Gemini Live) ----------

    private fun isOnline(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val n = cm.activeNetwork ?: return false
        val c = cm.getNetworkCapabilities(n) ?: return false
        return c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun geminiKey() = Prefs.str(this, "geminiKey", "").trim()

    private fun useOnline(): Boolean =
        Prefs.str(this, "engine", "auto") == "auto" && geminiKey().isNotEmpty() && isOnline()

    private fun toBytes(buf: ShortArray, n: Int): ByteArray {
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = buf[i].toInt()
            out[2 * i] = (v and 0xFF).toByte()
            out[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun startOnline() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Надайте доступ до мікрофона в застосунку «ШІ Клавіатура»")
            openApp(); return
        }
        vocabCache = Vocabulary(Prefs.vocab(this))
        composingActive = false
        onlineErrors = 0
        onlineActive = true
        connectGemini()
        recorder.live = false
        recorder.buffering = false
        recorder.onChunk = null
        recorder.onLimit = null
        recorder.onPcm = { buf, n -> gemini?.sendAudio(toBytes(buf, n)) }
        if (!recorder.start()) {
            destroyOnline()
            flash("Не вдалося запустити мікрофон")
            return
        }
        voice = Voice.RECORDING
        statusText = "Говоріть… (Gemini) натисніть ⏹, коли закінчите"
        render()
    }

    private fun connectGemini() {
        val gen = ++geminiGen
        gemini?.close()
        val tag = when (Prefs.language(this)) { "uk" -> "uk-UA"; "en" -> "en-US"; else -> "" }
        val g = GeminiLive(geminiKey(), tag, vocabCache.terms(), object : GeminiLive.Listener {
            override fun onReady() { ui.post { if (gen == geminiGen) onlineErrors = 0 } }
            override fun onInterim(text: String) { ui.post { if (gen == geminiGen) geminiInterim(text) } }
            override fun onFinal(text: String) { ui.post { if (gen == geminiGen) geminiFinal(text) } }
            override fun onError(msg: String, network: Boolean) {
                ui.post { if (gen == geminiGen) geminiError(msg, network) }
            }
            override fun onClosed() { ui.post { if (gen == geminiGen) geminiClosed() } }
        })
        gemini = g
        g.connect()
    }

    /** Чернетка поточної фрази: показуємо як «підкреслений» текст, який уточнюється. */
    private fun geminiInterim(t: String) {
        if (t.isBlank()) return
        currentInputConnection?.setComposingText(vocabCache.apply(t.trim()), 1)
        composingActive = true
    }

    /** Остаточний текст фрази замінює чернетку. */
    private fun geminiFinal(text: String) {
        val t = text.trim()
        if (t.isNotEmpty()) {
            commit(vocabCache.apply(t) + " ")
            afterKey()
        } else if (composingActive) {
            raw("")
            composingActive = false
        }
        if (!onlineActive) {
            ui.removeCallbacks(finishOnlineTask)
            ui.postDelayed(finishOnlineTask, 600)
        }
    }

    private fun geminiError(msg: String, network: Boolean) {
        if (!onlineActive) { endOnline(); return }
        if (network) switchToOffline() else failOnline(msg)
    }

    /** Сесія Gemini обмежена за часом, тож за потреби тихо перепідключаємось. */
    private fun geminiClosed() {
        if (!onlineActive) { endOnline(); return }
        if (++onlineErrors > 3) { failOnline("З'єднання з Gemini перервано"); return }
        ui.postDelayed({ if (onlineActive) connectGemini() }, 500)
    }

    /** Зв'язок зник: продовжуємо диктувати офлайн моделлю Whisper. */
    private fun switchToOffline() {
        if (composingActive) {
            currentInputConnection?.finishComposingText()
            composingActive = false
        }
        recorder.stop()
        destroyOnline()
        if (Prefs.modelFile(this).exists()) {
            startOffline()
            statusText = "Немає зв'язку, працюю офлайн. Говоріть… натисніть ⏹, коли закінчите"
            refreshStrip()
        } else {
            voice = Voice.IDLE
            flash("Немає інтернету, а офлайн-модель не завантажена")
            render()
        }
    }

    private fun destroyOnline() {
        onlineActive = false
        ui.removeCallbacks(finishOnlineTask)
        geminiGen++
        gemini?.close()
        gemini = null
        recorder.onPcm = null
    }

    private fun endOnline() {
        if (composingActive) {
            currentInputConnection?.finishComposingText()
            composingActive = false
        }
        recorder.stop()
        destroyOnline()
        voice = Voice.IDLE
        statusText = ""
        render()
    }

    private fun failOnline(msg: String) {
        if (composingActive) {
            currentInputConnection?.finishComposingText()
            composingActive = false
        }
        recorder.stop()
        destroyOnline()
        voice = Voice.IDLE
        flash(msg)
        render()
    }

    private fun flash(msg: String, ms: Long = 4000) {
        statusText = msg
        refreshStrip()
        ui.postDelayed({
            if (voice == Voice.IDLE && statusText == msg) { statusText = ""; refreshStrip() }
        }, ms)
    }

    /** Whisper на тиші вигадує типові фрази з субтитрів; відсіюємо їх. */
    private fun isPhantom(t: String): Boolean {
        val l = t.lowercase()
        return l.length < 60 && PHANTOMS.any { l.contains(it) }
    }

    private fun rms(a: FloatArray): Float {
        var s = 0.0
        for (x in a) s += x * x
        return sqrt(s / a.size).toFloat()
    }

    companion object {
        private val UK_ROWS = listOf("йцукенгшщзхї", "фівапролджє", "ячсмитьбюґ")
        private val EN_ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        private val SYM_ROWS = listOf("1234567890", "@#₴%&-+()/", "!\"':;?*=_")
        private const val UK_ALPHA = "абвгґдеєжзиіїйклмнопрстуфхцчшщьюя'"
        private const val EN_ALPHA = "abcdefghijklmnopqrstuvwxyz'"
        private val SENT_END = Regex("[.!?…]\\s$")
        private val EMAIL_RE = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
        private val SENT_END_BEFORE = Regex("[.!?…]\\s+$")
        private const val AI_ENDS = ".!?…"
        private const val CLIP_MAX = 20
        private val PHANTOMS = listOf(
            "дякую за перегляд", "дякуємо за перегляд", "субтитри", "продовження слідує",
            "thanks for watching", "subtitles by"
        )
        private val PUNCT = listOf(",", "?", "!", ":", ";", "-", "_", "'", "\"", "(", ")", "/", "@", "…")
        private val ALT_EXTRA = mapOf(
            "a" to listOf("à", "á", "â", "ä", "æ", "ã", "å", "ā"),
            "e" to listOf("è", "é", "ê", "ë", "ē"),
            "i" to listOf("î", "ï", "í", "ī", "ì"),
            "o" to listOf("ô", "ö", "ò", "ó", "œ", "ø", "ō", "õ"),
            "u" to listOf("û", "ü", "ù", "ú", "ū"),
            "s" to listOf("ß"), "c" to listOf("ç"), "n" to listOf("ñ"), "y" to listOf("ÿ"),
            "г" to listOf("ґ"), "і" to listOf("ї"), "е" to listOf("є")
        )
        private val GIF_CATS = listOf(
            "Тренди" to "", "Привіт" to "hello", "Дякую" to "thank you", "Так" to "yes", "Ні" to "no",
            "Ха-ха" to "lol", "Любов" to "love", "Сум" to "sad", "Ок" to "ok", "Вау" to "wow",
            "Обійми" to "hug", "Свято" to "celebrate"
        )

        /** Сусідні клавіші за розкладкою: для виправлення помилок «не туди натиснув». */
        private fun buildAdj(rows: List<String>): Map<Char, Set<Char>> {
            val pos = HashMap<Char, Pair<Float, Int>>()
            val off = floatArrayOf(0f, 0.5f, 1.5f)
            rows.forEachIndexed { r, str ->
                str.forEachIndexed { i, ch -> pos[ch] = Pair(i + off.getOrElse(r) { 0f }, r) }
            }
            val m = HashMap<Char, MutableSet<Char>>()
            for ((a, pa) in pos) {
                for ((b, pb) in pos) {
                    if (a != b && Math.abs(pa.first - pb.first) <= 1.0f && Math.abs(pa.second - pb.second) <= 1) {
                        m.getOrPut(a) { HashSet() }.add(b)
                    }
                }
            }
            return m
        }

        private val ADJ_UK = buildAdj(UK_ROWS)
        private val ADJ_EN = buildAdj(EN_ROWS)
        private val RED = 0xFFD32F2F.toInt()
        private val GRAY = 0xFF8A8D94.toInt()
    }
}
