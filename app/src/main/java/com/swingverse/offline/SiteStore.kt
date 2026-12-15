package com.swingverse.offline

import android.content.Context
import org.json.JSONObject
import java.io.File

data class Meta(
    val fingerprint: String,
    val updatedAt: Long,
    val files: Int,
    val bytes: Long,
    val etags: Map<String, String>,
)

/** The game's files on the device: a mirror of the site's paths under filesDir/site. */
class SiteStore(context: Context) {
    val root: File = File(context.filesDir, "site").apply { mkdirs() }
    private val metaFile = File(root, ".meta.json")

    /** Maps a URL path such as /assets/x.js to its file, or null if the path is unsafe. */
    fun file(path: String): File? {
        val rel = path.trimStart('/')
        if (rel.isEmpty() || rel.startsWith(".")) return null
        if (rel.split('/').any { it.isEmpty() || it == ".." || it == "." }) return null
        val f = File(root, rel)
        val ok = f.canonicalPath.startsWith(root.canonicalPath + File.separator)
        return if (ok) f else null
    }

    fun installed(): Boolean = metaFile.exists() && File(root, "index.html").exists()

    fun readMeta(): Meta? {
        if (!metaFile.exists()) return null
        return try {
            val j = JSONObject(metaFile.readText())
            val e = j.optJSONObject("etags")
            val map = HashMap<String, String>()
            if (e != null) {
                val keys = e.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = e.getString(k)
                }
            }
            Meta(j.getString("fingerprint"), j.getLong("updatedAt"), j.getInt("files"), j.getLong("bytes"), map)
        } catch (e: Exception) {
            null
        }
    }

    fun writeMeta(m: Meta) {
        val j = JSONObject()
        j.put("fingerprint", m.fingerprint)
        j.put("updatedAt", m.updatedAt)
        j.put("files", m.files)
        j.put("bytes", m.bytes)
        j.put("etags", JSONObject(m.etags))
        val tmp = File(root, ".meta.json.part")
        tmp.writeText(j.toString())
        if (metaFile.exists()) metaFile.delete()
        tmp.renameTo(metaFile)
    }

    fun sizeBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun clear() {
        root.deleteRecursively()
        root.mkdirs()
    }
}
