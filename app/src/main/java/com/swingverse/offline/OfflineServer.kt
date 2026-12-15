package com.swingverse.offline

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream

/**
 * Answers every request the game makes from the files on the device, as if this were the site.
 * Nothing else is allowed out: analytics, play counts and the online leaderboard get a plain 404,
 * which the game already handles (it keeps best times on the device when there is no database).
 */
class OfflineServer(
    private val store: SiteStore,
    private val sync: SiteSync,
    private val shim: String,
) {
    private val localScene = Regex("""^/__local(/scene/[0-9a-f]{16}-\d+)$""")
    private val staticPath = Regex("""^/(assets|island)/[\w.\-]+$""")

    fun handle(req: WebResourceRequest): WebResourceResponse? {
        val url = req.url
        if (url.host != Cfg.HOST) return status(404)
        val path = url.path ?: "/"
        val read = req.method == "GET" || req.method == "HEAD"

        // The page-side shim (offline-shim.js) reads decrypted scene blocks through here.
        val scene = localScene.matchEntire(path)
        if (scene != null && read) {
            val f = store.file(scene.groupValues[1])
            return if (f != null && f.isFile) file(f, "application/octet-stream") else status(404)
        }

        if (!read) return status(404)
        if (path.startsWith("/play") || path.startsWith("/race") || path == "/vitals" ||
            path.startsWith("/cdn-cgi") || path.startsWith("/scene/")
        ) {
            return status(404)
        }
        if (path == "/" || path == "/index.html") return page()

        var f = store.file(path)
        if ((f == null || !f.isFile) && (staticPath.matches(path) || ROOT_FILES.contains(path))) {
            f = sync.fallbackFetch(path) // missed by the crawler: fetched once if online
        }
        return if (f != null && f.isFile) file(f, mime(path)) else status(404)
    }

    private fun page(): WebResourceResponse {
        val f = store.file("/index.html")
        if (f == null || !f.isFile) return status(404)
        var html = f.readText(Charsets.UTF_8)
        val tag = "<script>$shim</script>"
        val i = html.indexOf("<head>")
        html = if (i >= 0) html.substring(0, i + 6) + tag + html.substring(i + 6) else tag + html
        return WebResourceResponse(
            "text/html", "utf-8", 200, "OK", HEADERS,
            ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)),
        )
    }

    private fun file(f: File, mime: String): WebResourceResponse {
        val text = mime.startsWith("text/") || mime == "application/json" || mime.endsWith("manifest+json")
        return WebResourceResponse(mime, if (text) "utf-8" else null, 200, "OK", HEADERS, FileInputStream(f))
    }

    private fun status(code: Int): WebResourceResponse =
        WebResourceResponse(
            "text/plain", "utf-8", code, if (code == 404) "Not Found" else "Error", HEADERS,
            ByteArrayInputStream(ByteArray(0)),
        )

    private fun mime(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html"
        "js", "mjs" -> "text/javascript"
        "css" -> "text/css"
        "json" -> "application/json"
        "mp3" -> "audio/mpeg"
        "webp" -> "image/webp"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "woff2" -> "font/woff2"
        "woff" -> "font/woff"
        "svg" -> "image/svg+xml"
        "ico" -> "image/x-icon"
        "webmanifest" -> "application/manifest+json"
        else -> "application/octet-stream"
    }

    companion object {
        private val HEADERS = mapOf(
            "Cache-Control" to "no-cache",
            "Access-Control-Allow-Origin" to "*",
        )
        private val ROOT_FILES = setOf(
            "/favicon.ico", "/manifest.webmanifest", "/apple-touch-icon.png",
            "/icon-192.png", "/icon-512.png", "/share.jpg",
        )
    }
}
