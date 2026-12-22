package com.example.aikeyboard

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Toast
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {
    private lateinit var col: LinearLayout
    private lateinit var modelStatus: TextView
    private lateinit var vocab: EditText
    private lateinit var keyField: EditText
    private lateinit var giphyField: EditText
    private lateinit var aiModelField: EditText
    private lateinit var claudeKeyField: EditText
    private lateinit var claudeModelField: EditText
    private lateinit var geminiStatus: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun sp() = Prefs.prefs(this)

    // ---------- допоміжні елементи інтерфейсу ----------

    private fun title(s: String) = col.addView(TextView(this).apply {
        text = s
        textSize = 19f
        setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(26), 0, dp(6))
    })

    private fun note(s: String) = col.addView(TextView(this).apply {
        text = s
        textSize = 13f
        setPadding(0, dp(4), 0, dp(4))
    })

    private fun button(s: String, f: () -> Unit) = col.addView(Button(this).apply {
        text = s
        isAllCaps = false
        setOnClickListener { f() }
    })

    private fun toggle(label: String, key: String, def: Boolean) = col.addView(Switch(this).apply {
        text = label
        isChecked = sp().getBoolean(key, def)
        setPadding(0, dp(8), 0, dp(8))
        setOnCheckedChangeListener { _, on -> sp().edit().putBoolean(key, on).apply() }
    })

    private fun slider(label: String, key: String, lo: Int, hi: Int, def: Int, unit: String) {
        val cur = sp().getInt(key, def).coerceIn(lo, hi)
        val tv = TextView(this).apply {
            text = "$label: $cur$unit"
            setPadding(0, dp(10), 0, 0)
        }
        col.addView(tv)
        col.addView(SeekBar(this).apply {
            max = hi - lo
            progress = cur - lo
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    tv.text = "$label: ${lo + p}$unit"
                    if (fromUser) sp().edit().putInt(key, lo + p).apply()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    private fun choice(label: String, key: String, opts: List<Pair<String, String>>, def: String) {
        col.addView(TextView(this).apply { text = label; setPadding(0, dp(10), 0, 0) })
        val s = Spinner(this)
        s.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, opts.map { it.second })
        s.setSelection(opts.indexOfFirst { it.first == sp().getString(key, def) }.coerceAtLeast(0))
        s.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                sp().edit().putString(key, opts[pos].first).apply()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        col.addView(s)
    }

    // ---------- екран ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(32))
        }

        col.addView(TextView(this).apply { text = "ШІ Клавіатура"; textSize = 28f })

        title("1. Підключення")
        button("Налаштування клавіатур (увімкнути)") {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        button("Вибрати цю клавіатуру") {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }
        button("Дозволити мікрофон") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }

        title("2. Модель розпізнавання мови")
        note("Завантажується один раз, далі все працює офлайн. Що більша модель, то точніше, але повільніше.")
        modelStatus = TextView(this).apply { setPadding(0, dp(6), 0, dp(6)) }
        col.addView(modelStatus)
        button("small (~180 МБ): швидка і добра, для більшості телефонів") { download(URL_SMALL) }
        button("large-v3-turbo (~570 МБ): найточніша, для потужних телефонів (від 8 ГБ ОЗП)") { download(URL_TURBO) }
        button("medium (~540 МБ): точна, але повільна") { download(URL_MEDIUM) }
        button("base (~60 МБ): найшвидша, українську розпізнає гірше") { download(URL_BASE) }
        button("Імпортувати свій файл моделі (.bin)") {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                REQ_IMPORT
            )
        }

        title("3. Голосовий ввід")
        choice(
            "Мова розпізнавання", "lang",
            listOf("uk" to "Українська", "auto" to "Автовизначення", "en" to "English"), "uk"
        )
        choice(
            "Режим: точність чи швидкість", "speed",
            listOf(
                "accurate" to "Найточніше (повільніше)",
                "balanced" to "Збалансовано",
                "fast" to "Найшвидше (трохи менша точність)"
            ), "balanced"
        )
        choice(
            "Де розпізнавати", "engine",
            listOf(
                "auto" to "Онлайн через Gemini, коли є інтернет; без інтернету офлайн",
                "offline" to "Завжди офлайн (аудіо нікуди не надсилається)"
            ), "auto"
        )
        note("Онлайн-режим: аудіо надсилається в Gemini Live API (Google). Потрібен ключ API з Google AI Studio (aistudio.google.com), він зберігається лише на цьому телефоні. Ціни дивіться на ai.google.dev/gemini-api/docs/pricing.")
        keyField = EditText(this).apply {
            hint = "Ключ API Gemini"
            setText(Prefs.str(this@MainActivity, "geminiKey", ""))
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        col.addView(keyField)
        geminiStatus = TextView(this).apply { setPadding(0, dp(6), 0, dp(6)) }
        col.addView(geminiStatus)
        button("Перевірити ключ Gemini") { testGemini() }
        toggle("Офлайн: текст вставляється після кожної паузи", "live", true)
        toggle("Показувати текст уже під час фрази (чернетка, яка уточнюється)", "partials", true)

        title("4. Вигляд")
        choice("Тема", "theme", Themes.names, "auto")
        choice("Шрифт", "font", Themes.fonts, "sans-serif")
        toggle("Жирний шрифт", "bold", false)
        toggle("Рядок цифр зверху", "numrow", true)
        slider("Висота кнопок", "keyH", 36, 80, 50, " dp")
        slider("Розмір шрифту", "fontSp", 12, 30, 20, " sp")
        slider("Відстань між кнопками", "gap", 0, 8, 3, " dp")
        slider("Заокруглення кнопок", "radius", 0, 24, 10, " dp")
        note("Зміни видно, коли клавіатура відкривається знову. Перевірити можна в полі внизу екрана.")

        title("5. Введення")
        toggle("Підказки слів зверху", "suggest", true)
        toggle("Автовиправлення", "autocorrect", true)
        toggle("Велика літера на початку речення", "autocap", true)
        toggle("Перемикати мову свайпом по пробілу (кнопка 🌐 зникає, смайлики й кома стають більшими)", "swipeLang", false)
        toggle("Запам'ятовувати імена, прізвища й пошту, які я вводив, і підказувати їх", "userMem", true)
        button("Забути запам'ятовані імена та пошту") {
            UserMem(this).apply { load(); clear() }
            Toast.makeText(this, "Забуто", Toast.LENGTH_SHORT).show()
        }
        toggle("Історія буфера обміну над цифрами (останні 20 копій; ✕ видаляє)", "clipboard", true)
        button("Забути слова, яким я скасував автовиправлення") {
            sp().edit().remove("learned").apply()
        }

        title("6. Відгук натискання")
        toggle("Спливаюча літера над кнопкою", "preview", true)
        toggle("Звук натискання", "sound", true)
        slider("Гучність звуку", "soundVol", 0, 100, 50, "%")
        toggle("Вібрація при натисканні", "haptic", true)
        slider("Сила вібрації", "hapticMs", 5, 40, 15, " мс")

        title("7. GIF (Giphy)")
        note("Щоб вставляти GIF, створіть безкоштовний ключ на developers.giphy.com (Create an API Key) і вставте його сюди. Безкоштовний ключ має ліміт запитів на годину. У панелі GIF показується позначка Powered by GIPHY. Не всі застосунки приймають GIF з клавіатури, тоді вставляється посилання.")
        giphyField = EditText(this).apply {
            hint = "Ключ API Giphy"
            setText(Prefs.str(this@MainActivity, "giphyKey", ""))
            setSingleLine(true)
        }
        col.addView(giphyField)

        title("8. ШІ-виправлення тексту (Gemini)")
        note("Gemini перевіряє речення, які ви набрали, і виправляє помилки з урахуванням змісту. Використовується той самий ключ Gemini, що й для голосу. Речення надсилаються в Gemini (Google). Не працює в полях паролів, пошти й посилань і в режимі інкогніто.")
        toggle("Виправляти речення за допомогою ШІ", "ai", true)
        choice(
            "Хто виправляє", "aiEngine",
            listOf("gemini" to "Gemini (ключ Gemini)", "claude" to "Claude (ключ API Anthropic)"), "gemini"
        )
        note("Диктування голосу через Claude недоступне: розпізнавання мови Claude працює лише в акаунті Claude.ai і не відкрите для ключа API. Але Claude можна використати для виправлення тексту: ключ створюється в console.anthropic.com, оплата за використання. Текст надсилається в Anthropic.")
        claudeKeyField = EditText(this).apply {
            hint = "Ключ API Claude (sk-ant-…)"
            setText(Prefs.str(this@MainActivity, "claudeKey", ""))
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        col.addView(claudeKeyField)
        claudeModelField = EditText(this).apply {
            hint = "Модель Claude (за замовчуванням claude-haiku-5-5)"
            setText(Prefs.str(this@MainActivity, "claudeModel", "claude-haiku-5-5"))
            setSingleLine(true)
        }
        col.addView(claudeModelField)
        choice(
            "Коли виправляти", "aiTrigger",
            listOf(
                "auto" to "Автоматично після кінця речення (. ! ?) або Enter",
                "button" to "Лише за кнопкою ✨ у панелі інструментів"
            ), "auto"
        )
        choice(
            "Наскільки сильно", "aiMode",
            listOf(
                "minimal" to "Лише помилки: літери, слова, розділові знаки",
                "wide" to "Ще й прибирати повтори та слова-паразити (ну, типу, короче)"
            ), "minimal"
        )
        aiModelField = EditText(this).apply {
            hint = "Модель Gemini (за замовчуванням gemini-3.5-flash-lite)"
            setText(Prefs.str(this@MainActivity, "aiModel", "gemini-3.5-flash-lite"))
            setSingleLine(true)
        }
        col.addView(aiModelField)
        note("Кнопка ✨ у панелі інструментів (значок «⋯» зліва вгорі) виправляє абзац перед курсором, а «↩» повертає останнє виправлення.")

        title("9. Мій словник: імена, прізвища, терміни")
        note("Один запис на рядок. «Олександр Шевченко» підкаже моделі написання. «шевченко=Шевченко» виправить результат після розпізнавання.")
        vocab = EditText(this).apply {
            setText(Prefs.vocab(this@MainActivity))
            minLines = 5
            gravity = Gravity.TOP
        }
        col.addView(vocab)

        title("Поле для перевірки клавіатури")
        col.addView(EditText(this).apply { hint = "Натисніть тут і спробуйте" })

        note("Словники слів для підказок: FrequencyWords (hermitdave), ліцензія CC BY-SA 4.0. Модель розпізнавання: Whisper (OpenAI) через whisper.cpp.")

        setContentView(ScrollView(this).apply { addView(col) })
        refreshModelStatus()
    }

    override fun onPause() {
        super.onPause()
        sp().edit()
            .putString("vocab", vocab.text.toString())
            .putString("geminiKey", keyField.text.toString().trim())
            .putString("giphyKey", giphyField.text.toString().trim())
            .putString("claudeKey", claudeKeyField.text.toString().trim())
            .putString("claudeModel", claudeModelField.text.toString().trim().ifEmpty { "claude-haiku-5-5" })
            .putString("aiModel", aiModelField.text.toString().trim().ifEmpty { "gemini-3.5-flash-lite" })
            .apply()
    }

    private fun testGemini() {
        val key = keyField.text.toString().trim()
        sp().edit().putString("geminiKey", key).apply()
        if (key.isEmpty()) { geminiStatus.text = "Вставте ключ API"; return }
        geminiStatus.text = "Перевіряю…"
        var g: GeminiLive? = null
        g = GeminiLive(key, "uk-UA", emptyList(), object : GeminiLive.Listener {
            override fun onReady() {
                runOnUiThread { geminiStatus.text = "Ключ працює, з'єднання з Gemini є" }
                g?.close()
            }
            override fun onInterim(text: String) {}
            override fun onFinal(text: String) {}
            override fun onError(msg: String, network: Boolean) {
                runOnUiThread { geminiStatus.text = msg }
                g?.close()
            }
            override fun onClosed() {
                runOnUiThread { geminiStatus.text = "З'єднання закрито до відповіді сервера" }
            }
        })
        g?.connect()
    }

    private fun refreshModelStatus() {
        val f = Prefs.modelFile(this)
        modelStatus.text = if (f.exists()) "Модель встановлена (${f.length() shr 20} МБ)"
        else "Модель не встановлена"
    }

    private fun download(url: String) {
        modelStatus.text = "Завантаження…"
        Thread {
            try {
                val tmp = File(filesDir, "model.tmp")
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 30000
                val total = c.contentLengthLong
                c.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val b = ByteArray(65536)
                        var done = 0L
                        var last = 0L
                        while (true) {
                            val n = input.read(b)
                            if (n < 0) break
                            out.write(b, 0, n)
                            done += n
                            val now = SystemClock.uptimeMillis()
                            if (now - last > 500) {
                                last = now
                                val msg = if (total > 0) "Завантажено ${done shr 20} з ${total shr 20} МБ"
                                else "Завантажено ${done shr 20} МБ"
                                runOnUiThread { modelStatus.text = msg }
                            }
                        }
                    }
                }
                tmp.renameTo(Prefs.modelFile(this))
                runOnUiThread { refreshModelStatus() }
            } catch (e: Exception) {
                runOnUiThread { modelStatus.text = "Помилка завантаження: ${e.message}" }
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        modelStatus.text = "Копіюю файл…"
        Thread {
            try {
                val tmp = File(filesDir, "model.tmp")
                contentResolver.openInputStream(uri)!!.use { i ->
                    tmp.outputStream().use { o -> i.copyTo(o) }
                }
                tmp.renameTo(Prefs.modelFile(this))
                runOnUiThread { refreshModelStatus() }
            } catch (e: Exception) {
                runOnUiThread { modelStatus.text = "Помилка: ${e.message}" }
            }
        }.start()
    }

    companion object {
        private const val REQ_IMPORT = 10
        private const val HF = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"
        private const val URL_SMALL = HF + "ggml-small-q5_1.bin"
        private const val URL_MEDIUM = HF + "ggml-medium-q5_0.bin"
        private const val URL_BASE = HF + "ggml-base-q5_1.bin"
        private const val URL_TURBO = HF + "ggml-large-v3-turbo-q5_0.bin"
    }
}
