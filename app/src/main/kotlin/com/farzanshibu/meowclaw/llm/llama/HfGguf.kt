package com.farzanshibu.meowclaw.llm.llama

import android.util.Log
import com.farzanshibu.meowclaw.data.AppJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class HfRepo(
    val id: String,
    val downloads: Long,
    val likes: Long,
)

enum class GgufKind { MODEL, MMPROJ, MTP }

data class HfGgufFile(
    val repoId: String,
    val path: String,
    val sizeBytes: Long,
    val kind: GgufKind,
) {
    val fileName: String get() = path.substringAfterLast('/')

    val sizeLabel: String
        get() = if (sizeBytes >= 1_000_000_000) "%.2f GB".format(sizeBytes / 1e9)
                else "%.0f MB".format(sizeBytes / 1e6)

    /** Stable key: repo + path. */
    val key: String get() = "$repoId|$path"

    val downloadUrl: String get() = HfGguf.downloadUrl(repoId, path)
}

object GgufClassifier {
    fun kindOf(path: String): GgufKind {
        val name = path.substringAfterLast('/').lowercase()
        return when {
            "mmproj" in name || "projector" in name -> GgufKind.MMPROJ
            Regex("""(^|[-_.])mtp([-_.]|$)""").containsMatchIn(name) -> GgufKind.MTP
            else -> GgufKind.MODEL
        }
    }
}

/** Live Hugging Face query: GGUF repos, and the .gguf files inside one repo. No key needed. */
object HfGguf {
    private const val TAG = "HfGguf"
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun downloadUrl(repoId: String, path: String): String {
        val encodedPath = path.split('/').joinToString("/") { enc(it) }
        return "https://huggingface.co/$repoId/resolve/main/$encodedPath"
    }

    suspend fun search(query: String, limit: Int = 20): List<HfRepo> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val url = "https://huggingface.co/api/models?search=${enc(q)}" +
            "&filter=gguf&sort=downloads&direction=-1&limit=$limit"
        runCatching {
            val req = Request.Builder().url(url).header("Accept", "application/json").build()
            http.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "HTTP ${resp.code}" }
                val arr = AppJson.parseToJsonElement(resp.body.string()) as JsonArray
                arr.mapNotNull { el ->
                    val o = el.jsonObject
                    val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    HfRepo(
                        id = id,
                        downloads = o["downloads"]?.jsonPrimitive?.longOrNull ?: 0L,
                        likes = o["likes"]?.jsonPrimitive?.longOrNull ?: 0L,
                    )
                }
            }
        }.onFailure { Log.w(TAG, "search($q) failed: ${it.message}") }.getOrDefault(emptyList())
    }

    suspend fun files(repoId: String): List<HfGgufFile> = withContext(Dispatchers.IO) {
        val url = "https://huggingface.co/api/models/$repoId/tree/main?recursive=true&limit=1000"
        runCatching {
            val req = Request.Builder().url(url).header("Accept", "application/json").build()
            http.newCall(req).execute().use { resp ->
                check(resp.isSuccessful) { "HTTP ${resp.code}" }
                val arr = AppJson.parseToJsonElement(resp.body.string()) as JsonArray
                arr.mapNotNull { el ->
                    val o = el.jsonObject
                    if (o["type"]?.jsonPrimitive?.contentOrNull != "file") return@mapNotNull null
                    val path = o["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    if (!path.endsWith(".gguf", ignoreCase = true)) return@mapNotNull null
                    val size = o["size"]?.jsonPrimitive?.longOrNull ?: 0L
                    val lfsSize = o["lfs"]?.jsonObject?.get("size")?.jsonPrimitive?.longOrNull ?: 0L
                    HfGgufFile(repoId, path, maxOf(size, lfsSize), GgufClassifier.kindOf(path))
                }
            }
        }.onFailure { Log.w(TAG, "files($repoId) failed: ${it.message}") }.getOrDefault(emptyList())
            .sortedWith(
                compareBy(
                    { if (it.kind == GgufKind.MODEL) 0 else 1 },
                    { it.fileName.lowercase() },
                ),
            )
    }
}
