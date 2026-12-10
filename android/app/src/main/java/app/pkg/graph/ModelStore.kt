package app.pkg.graph

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The three model files. They live in the app's folder on shared storage
 * (Android/data/app.pkg.graph/files/models), so they can also be copied over USB with adb.
 *
 * Qwen3.5-4B is the same model the desktop app uses (qwen3.5:4b), in Q4_0: the Hexagon NPU computes Q4_0,
 * Q8_0 and MXFP4 weights; Ollama's default Q4_K_M would fall back to the CPU.
 */
class ModelStore(ctx: Context) {
    class ModelFile(val key: String, val label: String, val name: String, val url: String, val size: Long)

    val dir: File = File(ctx.getExternalFilesDir(null), "models").apply { mkdirs() }

    val files = listOf(
        ModelFile("chat", "Qwen3.5 4B (text and photos)", "Qwen3.5-4B-Q4_0.gguf",
            "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_0.gguf", 2583221408),
        ModelFile("vision", "Qwen3.5 4B photo reader", "mmproj-Qwen3.5-4B-Q8_0.gguf",
            "https://huggingface.co/ggml-org/Qwen3.5-4B-GGUF/resolve/main/mmproj-Qwen3.5-4B-Q8_0.gguf", 366894560),
        ModelFile("embed", "nomic-embed-text v1.5 (search)", "nomic-embed-text-v1.5.Q8_0.gguf",
            "https://huggingface.co/nomic-ai/nomic-embed-text-v1.5-GGUF/resolve/main/nomic-embed-text-v1.5.Q8_0.gguf", 146146432),
    )

    fun file(key: String) = File(dir, files.first { it.key == key }.name)
    fun ready(m: ModelFile) = File(dir, m.name).let { it.exists() && it.length() == m.size }
    fun allReady() = files.all { ready(it) }

    @Volatile private var downloading = false
    @Volatile private var current = ""
    @Volatile private var done = 0L
    @Volatile private var error: String? = null

    fun status(): JSONObject {
        val arr = JSONArray()
        for (m in files) {
            val f = File(dir, m.name); val part = File(dir, m.name + ".part")
            arr.put(JSONObject().put("label", m.label).put("name", m.name).put("size", m.size)
                .put("have", if (f.exists()) f.length() else if (part.exists()) part.length() else 0L)
                .put("ready", ready(m)))
        }
        return JSONObject().put("files", arr).put("ready", allReady()).put("downloading", downloading)
            .put("current", current).put("error", error ?: JSONObject.NULL).put("dir", dir.absolutePath)
    }

    /** Downloads whatever is missing, resuming partial files. Runs on its own thread. */
    @Synchronized
    fun startDownload(onDone: () -> Unit) {
        if (downloading) return
        downloading = true; error = null
        Thread({
            try {
                for (m in files) if (!ready(m)) fetch(m)
                onDone()
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } finally {
                downloading = false; current = ""
            }
        }, "model-download").start()
    }

    private fun fetch(m: ModelFile) {
        current = m.label
        val part = File(dir, m.name + ".part")
        var have = if (part.exists()) part.length() else 0L
        val conn = URL(m.url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 20000; conn.readTimeout = 60000
        if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
        val code = conn.responseCode
        if (code == 200) have = 0L  // server ignored the range: start over
        else if (code != 206) throw RuntimeException("Download of ${m.name} failed (HTTP $code)")
        conn.inputStream.use { input ->
            FileOutputStream(part, have > 0).use { out ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n); done += n
                }
            }
        }
        if (part.length() != m.size) throw RuntimeException("${m.name} is incomplete (${part.length()} of ${m.size} bytes); try again")
        part.renameTo(File(dir, m.name))
    }
}
