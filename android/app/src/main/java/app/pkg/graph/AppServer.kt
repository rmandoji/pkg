package app.pkg.graph

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/**
 * The phone's stand-in for server.py: serves the web app, keeps graph.json and photos in the app's
 * private storage, forwards the /ollama/ routes to the on-device engine, and adds a few routes for the
 * setup and speed-test pages.
 */
class AppServer(private val ctx: Context, private val engine: Engine, private val models: ModelStore) {
    companion object { const val PORT = 8765 }

    private val shim = OllamaShim(engine)
    private val graphFile = File(ctx.filesDir, "graph.json")
    private val photosDir = File(ctx.filesDir, "photos")
    private val resultsDir = File(ctx.getExternalFilesDir(null), "benchmarks").apply { mkdirs() }
    private val server = HttpServer(PORT, ::route)

    fun start() = server.start()

    private fun route(r: Request): Response {
        val p = r.path
        return when {
            p.startsWith("/ollama/") -> shim.handle(p.removePrefix("/ollama"), r)
            p == "/api/graph" && r.method == "GET" -> Response.json(200,
                if (graphFile.exists()) graphFile.readText() else """{"version":1,"entities":{},"triples":[],"sources":[],"positions":{}}""")
            p == "/api/graph" && r.method == "PUT" -> saveGraph(r)
            p == "/api/photos" && r.method == "POST" -> savePhoto(r)
            p.startsWith("/photos/") -> photo(p.removePrefix("/photos/"))
            p == "/engine" && r.method == "GET" -> Response.json(200, engine.status().toString())
            p == "/engine" && r.method == "POST" -> {
                val b = JSONObject(r.text().ifBlank { "{}" })
                if (b.optBoolean("stop")) engine.stop() else engine.start(b.optString("device", engine.device), b.optJSONObject("config"))
                Response.json(200, engine.status().toString())
            }
            p == "/engine/log" -> Response(200, "text/plain; charset=utf-8",
                engine.log(if (r.query.contains("embed")) "embed" else "chat").toByteArray())
            p == "/models" && r.method == "GET" -> Response.json(200, models.status().toString())
            p == "/models/download" && r.method == "POST" -> {
                models.startDownload { engine.start(engine.device) }
                Response.json(200, models.status().toString())
            }
            p == "/bench/save" && r.method == "POST" -> saveBench(r)
            p == "/" -> asset("index.html")
            else -> asset(p.removePrefix("/"))
        }
    }

    private fun saveGraph(r: Request): Response {
        try { JSONObject(r.text()) } catch (e: Exception) { return Response.error(400, "invalid JSON") }
        // Write to a temporary file first so a crash never leaves a half-written graph.
        val tmp = File(ctx.filesDir, "graph.json.tmp")
        tmp.writeBytes(r.body)
        if (!tmp.renameTo(graphFile)) return Response.error(500, "could not save the graph")
        return Response.json(200, """{"ok":true}""")
    }

    private fun savePhoto(r: Request): Response {
        val b = try { JSONObject(r.text()) } catch (e: Exception) { return Response.error(400, "invalid upload") }
        val id = b.optString("id")
        if (!Regex("[a-z0-9]{6,40}").matches(id)) return Response.error(400, "bad photo id")
        val raw = try { android.util.Base64.decode(b.optString("data"), android.util.Base64.DEFAULT) }
            catch (e: Exception) { return Response.error(400, "invalid upload") }
        if (raw.size < 3 || raw[0] != 0xFF.toByte() || raw[1] != 0xD8.toByte() || raw.size > 15 * 1024 * 1024)
            return Response.error(400, "expected a JPEG under 15 MB")
        photosDir.mkdirs()
        File(photosDir, "$id.jpg").writeBytes(raw)
        return Response.json(200, JSONObject().put("ok", true).put("url", "/photos/$id.jpg").toString())
    }

    private fun photo(name: String): Response {
        if (!Regex("[a-z0-9]{6,40}\\.jpg").matches(name)) return Response.notFound()
        val f = File(photosDir, name)
        return if (f.exists()) Response(200, "image/jpeg", f.readBytes()) else Response.notFound()
    }

    private fun saveBench(r: Request): Response {
        val b = JSONObject(r.text())
        val name = "benchmark-" + android.os.Build.MODEL.replace(Regex("[^A-Za-z0-9_-]"), "-") + "-app.txt"
        val f = File(resultsDir, name)
        f.writeText(b.optString("text"))
        return Response.json(200, JSONObject().put("path", f.absolutePath).toString())
    }

    private fun asset(path: String): Response {
        if (path.contains("..")) return Response.notFound()
        return try {
            val bytes = ctx.assets.open(path).use { it.readBytes() }
            Response(200, mime(path), bytes)
        } catch (e: FileNotFoundException) {
            Response.notFound()
        }
    }

    private fun mime(p: String) = when (p.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html; charset=utf-8"; "js" -> "text/javascript; charset=utf-8"
        "css" -> "text/css"; "json" -> "application/json"; "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"; "svg" -> "image/svg+xml"; "txt" -> "text/plain; charset=utf-8"
        else -> "application/octet-stream"
    }
}
