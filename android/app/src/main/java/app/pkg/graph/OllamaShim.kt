package app.pkg.graph

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.sqrt

/**
 * Answers the Ollama API calls index.html makes (/api/tags, /api/show, /api/chat, /api/embed) by
 * translating them to llama-server's OpenAI-style API, so the web app runs unchanged on the phone.
 * Timing fields are filled from llama-server's own timings so speeds can be compared with Ollama's.
 */
class OllamaShim(private val engine: Engine) {
    companion object {
        const val CHAT_NAME = "qwen3.5:4b"
        const val EMBED_NAME = "nomic-embed-text"
    }

    fun handle(path: String, req: Request): Response = when (path) {
        "/api/version" -> Response.json(200, JSONObject().put("version", "llama.cpp").toString())
        "/api/tags" -> Response.json(200, JSONObject().put("models", JSONArray()
            .put(JSONObject().put("name", CHAT_NAME).put("model", CHAT_NAME))
            .put(JSONObject().put("name", EMBED_NAME).put("model", EMBED_NAME))).toString())
        "/api/show" -> show(JSONObject(req.text()))
        "/api/chat" -> chat(JSONObject(req.text()))
        "/api/embed" -> embed(JSONObject(req.text()))
        else -> Response.notFound()
    }

    private fun show(body: JSONObject): Response {
        val chat = body.optString("model").removeSuffix(":latest") == CHAT_NAME
        return Response.json(200, JSONObject()
            .put("capabilities", if (chat) JSONArray().put("completion").put("vision") else JSONArray().put("embedding"))
            .put("details", JSONObject().put("format", "gguf").put("quantization_level", if (chat) "Q4_0" else "Q8_0")
                .put("device", engine.device)).toString())
    }

    private fun notReady(): Response? {
        if (engine.awaitReady()) return null
        val why = engine.error ?: "the engine is ${engine.state}"
        return Response.error(503, "The on-device model isn't running: $why. Open the menu > Models & engine.")
    }

    private fun chat(body: JSONObject): Response {
        notReady()?.let { return it }
        val msgs = JSONArray()
        val inMsgs = body.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until inMsgs.length()) {
            val m = inMsgs.getJSONObject(i)
            val images = m.optJSONArray("images")
            if (images != null && images.length() > 0) {
                val parts = JSONArray().put(JSONObject().put("type", "text").put("text", m.optString("content")))
                for (j in 0 until images.length()) parts.put(JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + images.getString(j))))
                msgs.put(JSONObject().put("role", m.optString("role", "user")).put("content", parts))
            } else {
                msgs.put(JSONObject().put("role", m.optString("role", "user")).put("content", m.optString("content")))
            }
        }
        val opts = body.optJSONObject("options") ?: JSONObject()
        val out = JSONObject().put("messages", msgs).put("stream", false)
            .put("temperature", opts.optDouble("temperature", 0.8))
            .put("max_tokens", opts.optInt("num_predict", 2048))
        if (opts.has("seed")) out.put("seed", opts.getInt("seed"))
        if (opts.has("top_p")) out.put("top_p", opts.getDouble("top_p"))
        when (val fmt = body.opt("format")) {
            is JSONObject -> out.put("response_format", JSONObject().put("type", "json_schema")
                .put("json_schema", JSONObject().put("name", "output").put("schema", fmt)))
            "json" -> out.put("response_format", JSONObject().put("type", "json_object"))
        }
        // The app always sends think:false; Qwen3.5 would otherwise reason at length first.
        if (!body.optBoolean("think", true)) out.put("chat_template_kwargs", JSONObject().put("enable_thinking", false))

        val t0 = System.nanoTime()
        val (code, text) = post(Engine.CHAT_PORT, "/v1/chat/completions", out)
        val wall = System.nanoTime() - t0
        if (code != 200) return Response.error(code, errorText(text))
        val r = JSONObject(text)
        val choice = r.getJSONArray("choices").getJSONObject(0)
        val timings = r.optJSONObject("timings") ?: JSONObject()
        val usage = r.optJSONObject("usage") ?: JSONObject()
        val promptMs = timings.optDouble("prompt_ms", 0.0)
        val genMs = timings.optDouble("predicted_ms", 0.0)
        val res = JSONObject()
            .put("model", body.optString("model", CHAT_NAME))
            .put("message", JSONObject().put("role", "assistant").put("content", choice.getJSONObject("message").optString("content")))
            .put("done", true)
            .put("done_reason", if (choice.optString("finish_reason") == "length") "length" else "stop")
            .put("total_duration", wall)
            .put("load_duration", 0)
            // Tokens actually processed (a prompt prefix reused from the last request is not counted).
            .put("prompt_eval_count", timings.optInt("prompt_n", usage.optInt("prompt_tokens")))
            .put("prompt_eval_duration", (promptMs * 1e6).toLong())
            .put("prompt_tokens", usage.optInt("prompt_tokens"))
            .put("eval_count", timings.optInt("predicted_n", usage.optInt("completion_tokens")))
            .put("eval_duration", (genMs * 1e6).toLong())
            .put("device", engine.device)
        return Response.json(200, res.toString())
    }

    private fun embed(body: JSONObject): Response {
        notReady()?.let { return it }
        val input = when (val i = body.opt("input")) {
            is JSONArray -> i
            is String -> JSONArray().put(i)
            else -> JSONArray()
        }
        val t0 = System.nanoTime()
        val (code, text) = post(Engine.EMBED_PORT, "/v1/embeddings", JSONObject().put("input", input).put("model", EMBED_NAME))
        if (code != 200) return Response.error(code, errorText(text))
        val data = JSONObject(text).getJSONArray("data")
        val vecs = arrayOfNulls<JSONArray>(data.length())
        for (k in 0 until data.length()) {
            val d = data.getJSONObject(k)
            val v = d.getJSONArray("embedding")
            // Ollama returns unit-length vectors; do the same.
            var s = 0.0
            for (j in 0 until v.length()) s += v.getDouble(j) * v.getDouble(j)
            val n = if (s > 0) sqrt(s) else 1.0
            val out = JSONArray()
            for (j in 0 until v.length()) out.put(v.getDouble(j) / n)
            vecs[d.optInt("index", k)] = out
        }
        val arr = JSONArray(); vecs.forEach { arr.put(it ?: JSONArray()) }
        return Response.json(200, JSONObject().put("model", EMBED_NAME).put("embeddings", arr)
            .put("total_duration", System.nanoTime() - t0).put("device", engine.embedDevice).toString())
    }

    private fun errorText(text: String): String = try {
        val e = JSONObject(text).opt("error")
        if (e is JSONObject) e.optString("message", text) else e?.toString() ?: text
    } catch (_: Exception) { text.take(500) }

    private fun post(port: Int, path: String, body: JSONObject): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 5000; c.readTimeout = 15 * 60 * 1000
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val stream = if (code in 200..299) c.inputStream else (c.errorStream ?: c.inputStream)
        return code to stream.bufferedReader().use { it.readText() }
    }
}
