package app.pkg.graph

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Runs llama.cpp's llama-server (official Snapdragon build) as two local processes:
 * the chat/vision model on port 8081 and the embedding model on port 8082.
 *
 * "npu" puts every layer on the Hexagon NPU (--device HTP0); "cpu" keeps everything on the CPU cores,
 * like Ollama in Termux does. Switching restarts both processes.
 */
class Engine(private val ctx: Context, private val models: ModelStore) {
    companion object {
        const val CHAT_PORT = 8081
        const val EMBED_PORT = 8082
        const val TAG = "Engine"
    }

    private val nativeDir = ctx.applicationInfo.nativeLibraryDir
    private val exe = File(nativeDir, "libllama_server_exe.so")
    private val logDir = File(ctx.getExternalFilesDir(null), "logs").apply { mkdirs() }
    private val configFile = File(ctx.filesDir, "engine.json")

    @Volatile var device = "npu"; private set
    @Volatile var state = "stopped"; private set     // stopped | starting | ready | failed
    @Volatile var error: String? = null; private set
    @Volatile var embedDevice = ""; private set
    @Volatile var startSeconds = 0.0; private set
    private var config = JSONObject()
    private var chatProc: Process? = null
    private var embedProc: Process? = null
    private val lock = Object()
    private var generation = 0

    init {
        try { config = JSONObject(configFile.readText()) } catch (_: Exception) {}
        device = config.optString("device", "npu")
    }

    fun status(): JSONObject = JSONObject()
        .put("device", device).put("state", state).put("error", error ?: JSONObject.NULL)
        .put("embedDevice", embedDevice).put("startSeconds", startSeconds)
        .put("config", config).put("phone", android.os.Build.MODEL)
        .put("soc", if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MODEL else "")
        .put("llamaBuild", try { ctx.assets.open("llama-build.txt").bufferedReader().readText().trim() } catch (_: Exception) { "?" })

    fun log(which: String, maxBytes: Int = 20000): String {
        val f = File(logDir, "$which.log")
        if (!f.exists()) return ""
        val bytes = f.readBytes()
        return String(bytes, maxOf(0, bytes.size - maxBytes), minOf(bytes.size, maxBytes))
    }

    /**
     * Starts (or restarts) the engine on [newDevice] in the background.
     * [overrides] may carry "threads", "ctx", "env" (map of GGML_HEXAGON_* tuning variables) and "extraArgs".
     */
    fun start(newDevice: String, overrides: JSONObject? = null) {
        synchronized(lock) {
            device = if (newDevice == "cpu") "cpu" else "npu"
            config.put("device", device)
            if (overrides != null) for (k in overrides.keys()) config.put(k, overrides.get(k))
            configFile.writeText(config.toString())
            generation++
            state = "starting"; error = null; embedDevice = ""
            val gen = generation
            Thread({ run(gen) }, "engine-start").start()
        }
    }

    fun stop() {
        synchronized(lock) {
            generation++
            killAll()
            state = "stopped"
        }
    }

    /** Blocks until the engine is ready (or failed / timed out). Returns true when ready. */
    fun awaitReady(timeoutMs: Long = 15 * 60 * 1000L): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            when (state) {
                "ready" -> return true
                "failed", "stopped" -> return false
            }
            Thread.sleep(200)
        }
        return false
    }

    private fun killAll() {
        for (p in listOf(chatProc, embedProc)) {
            if (p != null) {
                p.destroy()
                try { if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly().waitFor() } catch (_: Exception) {}
            }
        }
        chatProc = null; embedProc = null
    }

    private fun run(gen: Int) {
        val t0 = System.currentTimeMillis()
        try {
            synchronized(lock) { if (gen != generation) return; killAll() }
            if (!models.allReady()) throw RuntimeException("The model files aren't downloaded yet.")
            val dev = device
            val chat = launch("chat", CHAT_PORT, dev, chatArgs(dev))
            synchronized(lock) { if (gen != generation) { chat.destroy(); return }; chatProc = chat }
            waitHealthy(chat, CHAT_PORT, "chat", gen)

            // The small embedding model follows the same device; if the NPU refuses it, the CPU runs it.
            var emb = launch("embed", EMBED_PORT, dev, embedArgs(dev))
            synchronized(lock) { if (gen != generation) { emb.destroy(); return }; embedProc = emb }
            embedDevice = dev
            try {
                waitHealthy(emb, EMBED_PORT, "embed", gen)
            } catch (e: Exception) {
                if (dev != "npu" || gen != generation) throw e
                Log.w(TAG, "embedding model failed on the NPU, using the CPU", e)
                emb.destroy()
                emb = launch("embed", EMBED_PORT, "cpu", embedArgs("cpu"))
                synchronized(lock) { embedProc = emb }
                embedDevice = "cpu"
                waitHealthy(emb, EMBED_PORT, "embed", gen)
            }
            if (gen == generation) {
                startSeconds = (System.currentTimeMillis() - t0) / 1000.0
                state = "ready"
            }
        } catch (e: Exception) {
            if (gen == generation) {
                Log.e(TAG, "engine failed", e)
                error = e.message ?: e.toString()
                state = "failed"
            }
        }
    }

    private fun deviceArgs(dev: String): List<String> {
        val threads = config.optInt("threads", if (dev == "npu") 4 else 8)
        return if (dev == "npu") listOf("--device", "HTP0", "-ngl", "99", "-t", "$threads")
        else listOf("--device", "none", "-ngl", "0", "-t", "$threads")
    }

    private fun chatArgs(dev: String): List<String> {
        val args = mutableListOf(
            "-m", models.file("chat").absolutePath,
            "--mmproj", models.file("vision").absolutePath,
            "-c", "${config.optInt("ctx", 8192)}",
            "-np", "1", "--jinja", "--no-webui",
        )
        if (dev == "cpu") args += "--no-mmproj-offload"
        args += deviceArgs(dev)
        config.optJSONArray("extraArgs")?.let { a -> for (i in 0 until a.length()) args += a.getString(i) }
        return args
    }

    private fun embedArgs(dev: String) = listOf(
        "-m", models.file("embed").absolutePath,
        "--embeddings", "-c", "2048", "-b", "2048", "-ub", "2048", "-np", "1", "--no-webui",
    ) + deviceArgs(dev)

    private fun launch(name: String, port: Int, dev: String, args: List<String>): Process {
        val cmd = listOf(exe.absolutePath, "--host", "127.0.0.1", "--port", "$port") + args
        val pb = ProcessBuilder(cmd)
        val env = pb.environment()
        // Our libraries first, then the phone's vendor libraries (Adreno OpenCL, FastRPC for the NPU).
        env["LD_LIBRARY_PATH"] = "$nativeDir:/vendor/lib64:/system/vendor/lib64"
        // Where the NPU side looks for its kernels (libggml-htp-v79.so on Snapdragon 8 Elite).
        env["ADSP_LIBRARY_PATH"] = "$nativeDir;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/vendor/dsp"
        env["GGML_HEXAGON_LIBHTP_DIR"] = nativeDir
        env["HOME"] = ctx.filesDir.absolutePath
        env["TMPDIR"] = ctx.cacheDir.absolutePath
        if (dev == "npu") {
            config.optJSONObject("env")?.let { e -> for (k in e.keys()) env[k] = e.getString(k) }
        }
        val log = File(logDir, "$name.log")
        log.writeText("$ ${cmd.joinToString(" ")}\n")
        pb.redirectErrorStream(true)
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        Log.i(TAG, "starting $name on $dev: ${cmd.joinToString(" ")}")
        return pb.start()
    }

    private fun waitHealthy(p: Process, port: Int, name: String, gen: Int) {
        val end = System.currentTimeMillis() + 10 * 60 * 1000L
        while (System.currentTimeMillis() < end) {
            if (gen != generation) throw RuntimeException("restarted")
            if (!p.isAlive) {
                val tail = log(name, 1500).lines().filter { it.isNotBlank() }.takeLast(8).joinToString("\n")
                throw RuntimeException("The $name model stopped while loading (exit ${p.exitValue()}).\n$tail")
            }
            try {
                val c = URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection
                c.connectTimeout = 1000; c.readTimeout = 2000
                if (c.responseCode == 200) return
            } catch (_: Exception) {}
            Thread.sleep(300)
        }
        throw RuntimeException("The $name model took more than 10 minutes to load.")
    }
}
