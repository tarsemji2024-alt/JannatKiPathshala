package com.tarsem.jkp

import android.content.Context
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.net.URL
import java.util.zip.ZipInputStream

/** हिंदी और English भाषा मॉडल: पहली बार डाउनलोड, फिर ऑफ़लाइन */
class Voice(private val context: Context) {
    private val urls = mapOf(
        "hi" to "https://alphacephei.com/vosk/models/vosk-model-small-hi-0.22.zip",
        "en" to "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip"
    )
    private val models = HashMap<String, Model>()
    private var service: SpeechService? = null

    private fun dir(lang: String) = File(context.filesDir, "vosk-models/$lang")
    fun ready(lang: String) = File(dir(lang), ".ready").exists()
    fun allReady() = urls.keys.all { ready(it) }

    /** background thread पर ही बुलाएँ */
    fun download(progress: (String) -> Unit) {
        for ((lang, url) in urls) {
            if (ready(lang)) continue
            val out = dir(lang)
            out.deleteRecursively()
            out.mkdirs()
            val connection = URL(url).openConnection()
            connection.connectTimeout = 20000
            connection.readTimeout = 60000
            var files = 0
            ZipInputStream(connection.getInputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.substringAfter('/')
                    if (name.isEmpty() || entry.isDirectory) continue
                    val file = File(out, name)
                    require(file.canonicalPath.startsWith(out.canonicalPath + File.separator))
                    file.parentFile?.mkdirs()
                    file.outputStream().use { zip.copyTo(it) }
                    progress("$lang मॉडल डाउनलोड हो रहा है… ${++files} फ़ाइलें")
                }
            }
            check(File(out, "conf").exists())
            File(out, ".ready").createNewFile()
        }
    }

    /** एक जवाब सुनें (ज़्यादा से ज़्यादा 7 सेकंड) */
    fun listen(lang: String, heard: (String) -> Unit) {
        stop()
        try {
            val model = models.getOrPut(lang) { Model(dir(lang).absolutePath) }
            val speech = SpeechService(Recognizer(model, 16000f), 16000f)
            service = speech
            var done = false
            fun finish(json: String?) {
                val text = JSONObject(json ?: "{}").optString("text")
                if (done || (text.isEmpty() && json != null)) return
                done = true
                stop()
                heard(text)
            }
            speech.startListening(object : RecognitionListener {
                override fun onPartialResult(hypothesis: String?) {}
                override fun onResult(hypothesis: String?) = finish(hypothesis)
                override fun onFinalResult(hypothesis: String?) = finish(hypothesis)
                override fun onError(exception: Exception?) = finish(null)
                override fun onTimeout() = finish(null)
            }, 7000)
        } catch (e: Exception) {
            heard("")
        }
    }

    fun stop() {
        service?.let { it.stop(); it.shutdown() }
        service = null
    }
}
