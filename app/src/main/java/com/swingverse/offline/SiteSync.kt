package com.swingverse.offline

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SyncCancelled : IOException("cancelled")

/**
 * Downloads the game from the live site into [SiteStore], and later brings it up to date.
 *
 * The site is a Vite build: every script, style, font, sound and picture has a content hash in
 * its name, so a changed file always has a new name. A sync therefore
 *   1. reads the home page and follows every file it names (scripts name more files),
 *   2. reads the island index for the map tiles,
 *   3. asks for the encrypted scene blocks the same way the game does and keeps them decrypted,
 *   4. downloads only what is missing, then swaps the page in and deletes what is no longer used.
 */
class SiteSync(private val store: SiteStore) {

    data class Progress(val done: Int, val total: Int, val bytes: Long, val label: String)
    data class SyncResult(val changed: Boolean, val files: Int, val bytes: Long)
    enum class Status { NOT_INSTALLED, UP_TO_DATE, UPDATE_AVAILABLE }

    private class Item(
        val path: String,
        val immutable: Boolean,
        val optional: Boolean = false,
        val scene: Boolean = false,
    )

    private class Fetched(val code: Int, val bytes: ByteArray?, val etag: String?)

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.MINUTES)
        .followRedirects(true)
        .build()

    // ---------------------------------------------------------------- public

    /** Cheap check: has the home page or the island index changed since the last sync? */
    fun checkUpdate(): Status {
        val meta = store.readMeta()
        if (meta == null || !store.installed()) return Status.NOT_INSTALLED
        val home = fetch("/")
        val index = fetch("/island/index.json")
        val hb = home.bytes ?: throw IOException("HTTP ${home.code}")
        val ib = index.bytes ?: throw IOException("HTTP ${index.code}")
        val fp = fingerprint(cleanHtml(String(hb, Charsets.UTF_8)), ib)
        return if (fp == meta.fingerprint) Status.UP_TO_DATE else Status.UPDATE_AVAILABLE
    }

    /** Safety net used while playing: a static file that was missed is fetched when online. */
    fun fallbackFetch(path: String): File? {
        return try {
            val target = store.file(path) ?: return null
            val bytes = fetch(path).bytes ?: return null
            writeAtomic(target, bytes, mutable = false)
        } catch (e: Exception) {
            null
        }
    }

    fun sync(cancel: AtomicBoolean, cb: (Progress) -> Unit): SyncResult {
        val root = store.root
        val old = store.readMeta()
        val plan = LinkedHashMap<String, Item>()
        val parts = Collections.synchronizedList(ArrayList<Pair<File, File>>())
        val etags = ConcurrentHashMap<String, String>()
        old?.etags?.let { etags.putAll(it) }
        val changed = AtomicInteger(0)
        val bytesIn = AtomicLong(0)

        fun check() {
            if (cancel.get() || Thread.currentThread().isInterrupted) throw SyncCancelled()
        }

        fun add(path: String, immutable: Boolean, optional: Boolean = false, scene: Boolean = false) {
            if (!plan.containsKey(path)) plan[path] = Item(path, immutable, optional, scene)
        }

        // Makes sure one file is on the device. Returns the file to read, or null if an
        // optional file does not exist on the site.
        fun ensure(item: Item): File? {
            val target = store.file(item.path) ?: throw IOException("Invalid path: ${item.path}")
            if (item.immutable && target.exists() && target.length() > 0) return target
            if (item.scene) {
                val data = fetchScene(item.path)
                changed.incrementAndGet()
                bytesIn.addAndGet(data.size.toLong())
                return writeAtomic(target, data, mutable = false)
            }
            val tag = if (!item.immutable && target.exists()) etags[item.path] else null
            val r = fetch(item.path, tag)
            if (r.code == 304) return target
            val data = r.bytes
            if (data == null) {
                if (item.optional) return null
                throw IOException("HTTP ${r.code} — ${item.path}")
            }
            r.etag?.let { etags[item.path] = it }
            changed.incrementAndGet()
            bytesIn.addAndGet(data.size.toLong())
            val out = writeAtomic(target, data, mutable = !item.immutable)
            if (!item.immutable) parts.add(Pair(out, target))
            return out
        }

        // 1. the home page --------------------------------------------------
        check()
        cb(Progress(0, 0, 0, "Connecting to the game site…"))
        val home = retry { fetch("/") }
        val homeBytes = home.bytes ?: throw IOException("Could not open the game site (HTTP ${home.code})")
        val html = cleanHtml(String(homeBytes, Charsets.UTF_8))

        for (m in ATTR.findAll(html)) {
            val p = localPath(m.groupValues[1]) ?: continue
            if (p == "/index.html") continue
            val code = p.endsWith(".js") || p.endsWith(".css")
            add(p, immutable = p.startsWith("/assets/"), optional = !code)
        }
        for (p in listOf("/favicon.ico", "/manifest.webmanifest", "/apple-touch-icon.png", "/icon-192.png", "/icon-512.png", "/share.jpg")) {
            add(p, immutable = false, optional = true)
        }

        // 2. follow the scripts and styles: they name every other file ----------
        val resolved = HashSet<String>()
        val scanned = HashSet<String>()
        val queue = ArrayDeque<String>()
        plan.keys.filter { it.endsWith(".js") || it.endsWith(".css") }.forEach { queue.addLast(it) }
        while (queue.isNotEmpty()) {
            check()
            val p = queue.removeFirst()
            if (!scanned.add(p)) continue
            val item = plan[p] ?: continue
            cb(Progress(0, 0, bytesIn.get(), p.substringAfterLast('/')))
            val f = retry { ensure(item) }
            resolved.add(p)
            if (f == null) {
                plan.remove(p)
                continue
            }
            val text = f.readText(Charsets.UTF_8)
            for (m in HASHED.findAll(text)) {
                val q = "/assets/" + m.groupValues[1]
                if (!plan.containsKey(q)) {
                    add(q, immutable = true, optional = true)
                    if (q.endsWith(".js") || q.endsWith(".css")) queue.addLast(q)
                }
            }
            for (m in SCENE.findAll(text)) {
                add("/scene/" + m.groupValues[1], immutable = true, scene = true)
            }
        }

        // 3. the island map ------------------------------------------------------
        val indexItem = Item("/island/index.json", immutable = false)
        plan[indexItem.path] = indexItem
        val indexFile = retry { ensure(indexItem) } ?: throw IOException("Could not read island/index.json")
        resolved.add(indexItem.path)
        val indexBytes = indexFile.readBytes()
        try {
            val index = JSONObject(String(indexBytes, Charsets.UTF_8))
            val named = index.getJSONObject("files")
            val keys = named.keys()
            while (keys.hasNext()) add("/island/" + named.getString(keys.next()), immutable = true)
            val tiles = index.getJSONArray("tiles")
            for (i in 0 until tiles.length()) add("/island/" + tiles.getJSONArray(i).getString(2), immutable = true)
        } catch (e: JSONException) {
            throw IOException("The map data format changed on the site: ${e.message}")
        }
        add("/island/plan.json", immutable = false)

        // 4. download what is missing, four at a time ------------------------------
        val total = plan.size + 1
        val done = AtomicInteger(resolved.size)
        val pending = plan.values.filter { it.path !in resolved }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = pending.map { item ->
                pool.submit(
                    Callable {
                        check()
                        retry { ensure(item) }
                        val n = done.incrementAndGet()
                        cb(Progress(n, total, bytesIn.get(), item.path.substringAfterLast('/')))
                    },
                )
            }
            for (f in futures) {
                try {
                    f.get()
                } catch (e: ExecutionException) {
                    throw (e.cause ?: e)
                }
            }
        } finally {
            pool.shutdownNow()
        }
        check()

        // 5. commit: swap the changing files in (the page last), drop what is unused ---
        val fp = fingerprint(html, indexBytes)
        val htmlTarget = File(root, "index.html")
        val htmlPart = File(root, "index.html.part")
        htmlPart.writeText(html, Charsets.UTF_8)
        val swap = ArrayList<Pair<File, File>>(parts)
        swap.add(Pair(htmlPart, htmlTarget))
        for ((part, target) in swap) {
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) throw IOException("Could not save ${target.name}")
        }

        val keep = HashSet<String>()
        plan.keys.forEach { keep.add(it.trimStart('/')) }
        keep.add("index.html")
        root.walkTopDown().filter { it.isFile }.toList().forEach { f ->
            val rel = f.relativeTo(root).path.replace(File.separatorChar, '/')
            if (!rel.startsWith(".") && rel !in keep) f.delete()
        }
        root.walkBottomUp().filter { it.isDirectory && it != root && (it.list()?.isEmpty() == true) }.toList().forEach { it.delete() }

        val size = store.sizeBytes()
        store.writeMeta(Meta(fp, System.currentTimeMillis(), plan.size + 1, size, HashMap(etags)))
        cb(Progress(total, total, bytesIn.get(), "Done"))
        return SyncResult(changed.get() > 0 || fp != old?.fingerprint, plan.size + 1, size)
    }

    // ---------------------------------------------------------------- internals

    private fun request(path: String) =
        Request.Builder().url(Cfg.ORIGIN + path).header("User-Agent", Cfg.UA).header("Accept", "*/*")

    private fun fetch(path: String, ifNoneMatch: String? = null): Fetched {
        val b = request(path).header("Cache-Control", "no-cache")
        if (ifNoneMatch != null) b.header("If-None-Match", ifNoneMatch)
        return http.newCall(b.build()).execute().use { r ->
            when {
                r.code == 304 -> Fetched(304, null, ifNoneMatch)
                !r.isSuccessful -> Fetched(r.code, null, null)
                else -> Fetched(r.code, r.body!!.bytes(), r.header("ETag"))
            }
        }
    }

    /**
     * The game's own handshake (see src/delivery.js in the game's source): send a one-time P-256
     * public key by POST, receive serverKey(65) + iv(12) + AES-GCM(block), where the AES key is the
     * ECDH shared secret and the request path is authenticated data. The decrypted block is kept.
     */
    private fun fetchScene(path: String): ByteArray {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"))
        val pair = gen.generateKeyPair()
        val pub = pair.public as ECPublicKey
        val raw = ByteArray(65)
        raw[0] = 4
        System.arraycopy(fixed32(pub.w.affineX), 0, raw, 1, 32)
        System.arraycopy(fixed32(pub.w.affineY), 0, raw, 33, 32)

        val call = request(path)
            .header("Origin", Cfg.ORIGIN)
            .header("Cache-Control", "no-store")
            .post(raw.toRequestBody(null))
            .build()
        val resp = http.newCall(call).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} — $path")
            r.body!!.bytes()
        }
        if (resp.size < 77 + 16) throw IOException("Invalid reply from the site ($path)")

        val x = BigInteger(1, resp.copyOfRange(1, 33))
        val y = BigInteger(1, resp.copyOfRange(33, 65))
        val serverKey = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), pub.params))
        val agree = KeyAgreement.getInstance("ECDH")
        agree.init(pair.private)
        agree.doPhase(serverKey, true)
        val secret = agree.generateSecret()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(secret, "AES"), GCMParameterSpec(128, resp, 65, 12))
        cipher.updateAAD(path.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(resp, 77, resp.size - 77)
    }

    private fun fixed32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        val out = ByteArray(32)
        val n = minOf(b.size, 32)
        System.arraycopy(b, b.size - n, out, 32 - n, n)
        return out
    }

    private fun writeAtomic(target: File, data: ByteArray, mutable: Boolean): File {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        part.writeBytes(data)
        if (mutable) return part
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("Could not save ${target.name}")
        return target
    }

    private fun <T> retry(times: Int = 3, block: () -> T): T {
        var last: Exception? = null
        for (i in 1..times) {
            try {
                return block()
            } catch (e: SyncCancelled) {
                throw e
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Exception) {
                last = e
                Thread.sleep(700L * i)
            }
        }
        throw last ?: IOException("failed")
    }

    private fun fingerprint(page: String, indexJson: ByteArray): String =
        sha256(page.toByteArray(Charsets.UTF_8)) + "|" + sha256(indexJson)

    private fun sha256(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun cleanHtml(s: String): String = BEACON.replace(s, "")

    /** A reference found in the page, as a path on the site; null if it points elsewhere. */
    private fun localPath(ref0: String): String? {
        var ref = ref0.trim()
        if (ref.isEmpty() || ref.startsWith("#") || ref.startsWith("//")) return null
        if (SCHEME.containsMatchIn(ref)) {
            if (!ref.startsWith(Cfg.ORIGIN + "/")) return null
            ref = ref.removePrefix(Cfg.ORIGIN)
        }
        ref = ref.substringBefore('#').substringBefore('?')
        while (ref.startsWith("./")) ref = ref.substring(2)
        if (!ref.startsWith("/")) ref = "/$ref"
        if (ref == "/" || ref.contains("..")) return null
        return ref
    }

    companion object {
        private val ATTR = Regex("""(?:src|href)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val SCHEME = Regex("""^[a-zA-Z][a-zA-Z0-9+.\-]*:""")
        private val BEACON = Regex("""<script[^>]*cloudflareinsights[^>]*>\s*</script>""", RegexOption.IGNORE_CASE)

        // A built file name: stem, a dash, an 8-character content hash, an extension.
        private val HASHED = Regex(
            """(?<![A-Za-z0-9_.\-])([A-Za-z0-9_]+(?:-[A-Za-z0-9_]+)*-[A-Za-z0-9_\-]{8}\.(?:js|css|mp3|webp|woff2|woff|png|jpg|svg))""",
        )
        private val SCENE = Regex("""scene/([0-9a-f]{16}-\d+)""")
    }
}
