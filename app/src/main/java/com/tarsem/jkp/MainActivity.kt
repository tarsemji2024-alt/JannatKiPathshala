package com.tarsem.jkp

import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private data class Q(val q: String, val answer: String)

    private lateinit var data: JSONObject
    private lateinit var box: LinearLayout
    private var tts: TextToSpeech? = null
    private var onHome = true
    private val prefs by lazy { getSharedPreferences("jkp", MODE_PRIVATE) }
    private val goal = 20
    private val voice by lazy { Voice(this) }
    private var downloading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        data = JSONObject(assets.open("data.json").bufferedReader().use { it.readText() })
        tts = TextToSpeech(this) { }
        home()
        downloadModels()
    }

    private fun downloadModels() {
        if (downloading || voice.allReady()) return
        downloading = true
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("⬇️ भाषा मॉडल (केवल पहली बार)")
            .setMessage("इंटरनेट चालू रखें…")
            .setCancelable(false)
            .show()
        Thread {
            val ok = try {
                voice.download { msg -> runOnUiThread { dialog.setMessage(msg) } }
                true
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                downloading = false
                if (!isDestroyed) {
                    dialog.dismiss()
                    toast(if (ok) "✅ भाषा मॉडल तैयार है" else "डाउनलोड नहीं हुआ, इंटरनेट चालू करके ऐप दोबारा खोलें")
                }
            }
        }.start()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun screen(title: String) {
        tts?.stop()
        voice.stop()
        onHome = false
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#FFF6E5"))
            fitsSystemWindows = true
            addView(box)
        })
        label(title, 26f)
    }

    private fun label(text: String, size: Float = 20f) = TextView(this).also {
        it.text = text
        it.textSize = size
        it.setTextColor(Color.parseColor("#17132B"))
        it.gravity = Gravity.CENTER
        it.setPadding(0, dp(8), 0, dp(8))
        box.addView(it)
    }

    private fun button(text: String, color: String = "#1B7F4B", click: (Button) -> Unit) =
        Button(this).also { b ->
            b.text = text
            b.textSize = 19f
            b.isAllCaps = false
            b.setTextColor(Color.WHITE)
            b.background = GradientDrawable().apply {
                setColor(Color.parseColor(color))
                cornerRadius = dp(14).toFloat()
            }
            b.setPadding(dp(12), dp(14), dp(12), dp(14))
            box.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            b.setOnClickListener { click(b) }
        }

    private fun speak(text: String, lang: String = "hi") {
        tts?.language = java.util.Locale(lang, "IN")
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jkp")
    }

    // ---------- आज का लक्ष्य ----------
    private fun today() = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
    private fun todayScore() = if (prefs.getString("day", "") == today()) prefs.getInt("score", 0) else 0
    private fun addPoint() {
        prefs.edit().putString("day", today()).putInt("score", todayScore() + 1)
            .putInt("stars", prefs.getInt("stars", 0) + 1).apply()
    }

    private fun wrongList(): MutableSet<String> =
        prefs.getStringSet("wrong", emptySet())!!.toMutableSet()

    private fun home() {
        screen("जन्नत की पाठशाला")
        onHome = true
        val photo = assets.open("jannat.jpg").use { BitmapFactory.decodeStream(it) }
        box.addView(ImageView(this).apply { setImageBitmap(photo) }, LinearLayout.LayoutParams(-1, dp(180)))
        val done = todayScore()
        label("⭐ कुल सितारे: ${prefs.getInt("stars", 0)}\nआज का लक्ष्य: ${minOf(done, goal)}/$goal" +
            if (done >= goal) "  🎉 पूरा" else "")
        button("📚 कहानियाँ", "#1971C2") { stories() }
        button("🔢 गिनती 1 से 100", "#E8590C") { counting() }
        button("✖️ पहाड़े", "#A61E4D") { tables() }
        button("🧠 सामान्य ज्ञान प्रश्नोत्तरी") { quiz("सामान्य ज्ञान", questions("gk")) }
        button("🔤 English quiz") { quiz("English quiz", questions("en"), "en") }
        button("🧮 गणित अभ्यास", "#5F3DC4") { maths() }
        val wrong = wrongList()
        button("🔁 गलत सवाल दोहराओ (${wrong.size})", "#495057") {
            val list = (questions("gk") + questions("en")).filter { it.q in wrong }
            if (list.isEmpty()) speak("अभी कोई गलत सवाल नहीं है") else quiz("दोहराई", list)
        }
    }

    private fun questions(key: String): List<Q> {
        val a: JSONArray = data.getJSONArray(key)
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Q(o.getString("q"), o.getJSONArray("a").getString(0))
        }
    }

    private fun stories() {
        screen("कहानियाँ")
        val a = data.getJSONArray("stories")
        for (i in 0 until a.length()) {
            val s = a.getJSONObject(i)
            val title = s.getString("t")
            button(title, "#1971C2") {
                val text = s.getString("x")
                val lang = if (title.first() in 'A'..'Z') "en" else "hi"
                screen(title)
                label(text, 22f)
                button("🔊 सुनो") { speak(text, lang) }
                button("⬅️ और कहानियाँ", "#495057") { stories() }
            }
        }
    }

    private fun counting() {
        screen("गिनती")
        val n = data.getJSONArray("num")
        for (i in 0 until n.length()) {
            val word = n.getString(i)
            button("${i + 1}  -  $word", "#E8590C") { speak(word) }
        }
    }

    private fun tables() {
        screen("पहाड़े")
        for (t in 2..20) button("$t का पहाड़ा", "#A61E4D") {
            val text = (1..10).joinToString("\n") { "$t × $it = ${t * it}" }
            screen("$t का पहाड़ा")
            label(text, 26f)
            button("🔊 सुनो") { speak(text.replace("×", "गुणा").replace("=", "बराबर")) }
            button("⬅️ और पहाड़े", "#495057") { tables() }
        }
    }

    private fun maths() {
        val a = (2..20).random()
        val b = (2..10).random()
        val (q, ans) = when ((0..2).random()) {
            0 -> "$a + $b = ?" to a + b
            1 -> "${a + b} - $b = ?" to a
            else -> "$a × $b = ?" to a * b
        }
        val options = (listOf(ans) + listOf(ans + 1, ans + 2, ans + 10)).shuffled()
        ask("गणित अभ्यास", q, ans.toString(), options.map { it.toString() }, "hi", null) { maths() }
    }

    private fun quiz(title: String, list: List<Q>, lang: String = "hi") {
        val pool = (questions("gk") + questions("en")).map { it.answer }.distinct()
        val order = list.shuffled()
        fun show(i: Int) {
            val q = order[i % order.size]
            val same = (if (lang == "en") questions("en") else questions("gk")).map { it.answer }
            val others = (same + pool).distinct().filter { it != q.answer }
            val options = (others.take(40).shuffled().take(3) + q.answer).shuffled()
            ask(title, q.q, q.answer, options, lang, q.q) { show(i + 1) }
        }
        show(0)
    }

    private fun ask(title: String, q: String, answer: String, options: List<String>,
                    lang: String, key: String?, next: () -> Unit) {
        screen(title)
        label(q, 24f)
        button("🔊 सवाल सुनो", "#495057") { speak(q, lang) }
        var answered = false
        var first = true
        val choices = HashMap<String, Button>()
        button("🎤 बोलकर जवाब दो", "#E8590C") {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0) {
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1)
            } else if (!voice.ready(lang)) {
                downloadModels()
            } else {
                tts?.stop()
                toast("बोलिए…")
                voice.listen(lang) { heard ->
                    val said = " $heard ".lowercase()
                    val match = choices.keys.firstOrNull { o -> spoken(o).any { said.contains(" $it ") } }
                    if (match != null) choices[match]?.performClick()
                    else toast("समझ नहीं आया: $heard")
                }
            }
        }
        options.forEach { option ->
            choices[option] = button(option, "#1971C2") { b ->
                if (answered) return@button
                if (option == answer) {
                    answered = true
                    b.background.setTint(Color.parseColor("#2F9E44"))
                    if (first) addPoint()
                    if (first && key != null) prefs.edit().putStringSet("wrong", wrongList().apply { remove(key) }).apply()
                    speak("शाबाश")
                    button("अगला सवाल ➡️") { next() }
                } else {
                    first = false
                    b.background.setTint(Color.parseColor("#C92A2A"))
                    if (key != null) prefs.edit().putStringSet("wrong", wrongList().apply { add(key) }).apply()
                    speak("फिर से कोशिश करो")
                }
            }
        }
    }

    /** किसी विकल्प के बोले जा सकने वाले रूप */
    private fun spoken(option: String): List<String> {
        option.toIntOrNull()?.let { n ->
            val words = data.getJSONArray("num")
            return listOfNotNull(option, if (n in 1..words.length()) words.getString(n - 1) else null)
        }
        for (key in listOf("gk", "en")) {
            val list = data.getJSONArray(key)
            for (i in 0 until list.length()) {
                val a = list.getJSONObject(i).getJSONArray("a")
                if (a.getString(0) == option) return (0 until a.length()).map { a.getString(it).lowercase() }
            }
        }
        return listOf(option.lowercase())
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (onHome) super.onBackPressed() else home()
    }

    override fun onDestroy() {
        voice.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
