package com.farzanshibu.meowclaw.llm.llama

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

sealed interface LlamaFileState {
    data object NotDownloaded : LlamaFileState
    data class Downloading(val bytes: Long, val total: Long) : LlamaFileState {
        val progress: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
    }
    data object Ready : LlamaFileState
    data class Failed(val message: String) : LlamaFileState
}

/** One .gguf file on disk. */
data class LocalGguf(
    val repoId: String,
    val path: String,
    val file: File,
    val kind: GgufKind,
    val sizeBytes: Long,
) {
    val fileName: String get() = file.name
    val sizeLabel: String
        get() = if (sizeBytes >= 1_000_000_000) "%.2f GB".format(sizeBytes / 1e9)
                else "%.0f MB".format(sizeBytes / 1e6)
    val key: String get() = "$repoId|$path"
}

/**
 * M1: downloads GGUF files from Hugging Face into app storage.
 * Layout: filesDir/llama/models/<owner>__<name>/<file>.gguf
 *   - repo.txt inside the folder holds the original "owner/name"
 *   - companion files (mmproj, MTP head) of the same repo sit in the same folder,
 *     which is exactly what llama.cpp / BigMoeOnEdge expect when they auto-pair them.
 * Serving the model is M2.
 */
class LlamaModelStore(context: Context) {
    private val root = File(context.filesDir, "llama/models")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .build()

    private val statesFlow = MutableStateFlow<Map<String, LlamaFileState>>(emptyMap())
    val states: StateFlow<Map<String, LlamaFileState>> = statesFlow.asStateFlow()

    fun localFiles(): List<LocalGguf> {
        if (!root.isDirectory) return emptyList()
        val out = mutableListOf<LocalGguf>()
        root.listFiles { f -> f.isDirectory }?.forEach { dir ->
            val repo = File(dir, "repo.txt").takeIf { it.isFile }?.readText()?.trim().orEmpty()
                .ifEmpty { dir.name.replace("__", "/") }
            dir.listFiles { f -> f.isFile && f.name.endsWith(".gguf", ignoreCase = true) }?.forEach { f ->
                val path = f.name.replace("__", "/")
                out += LocalGguf(repo, path, f, GgufClassifier.kindOf(path), f.length())
            }
        }
        return out.sortedWith(compareBy({ it.repoId.lowercase() }, { it.fileName.lowercase() }))
    }

    fun usedBytes(): Long = root.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    fun stateOf(key: String): LlamaFileState {
        statesFlow.value[key]?.let { return it }
        return if (fileFor(key)?.isFile == true) LlamaFileState.Ready else LlamaFileState.NotDownloaded
    }

    fun download(file: HfGgufFile) {
        val key = file.key
        if (jobs[key]?.isActive == true) return
        set(key, LlamaFileState.Downloading(0L, file.sizeBytes))
        jobs[key] = scope.launch {
            val target = fileFor(key) ?: return@launch
            val part = File(target.parentFile, target.name + ".part")
            try {
                target.parentFile?.mkdirs()
                val existing = if (part.isFile) part.length() else 0L
                val req = Request.Builder().url(file.downloadUrl)
                    .apply { if (existing > 1) header("Range", "bytes=$existing-") }
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful && resp.code != 206) error("HTTP ${resp.code}")
                    val append = resp.code == 206
                    var written = if (append) existing else 0L
                    resp.body.byteStream().use { input ->
                        java.io.FileOutputStream(part, append).use { out ->
                            val buf = ByteArray(256 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                written += n
                                set(key, LlamaFileState.Downloading(written, maxOf(file.sizeBytes, written)))
                            }
                        }
                    }
                }
                check(part.renameTo(target)) { "Could not store ${target.name}" }
                val magic = target.inputStream().use { ins -> ByteArray(4).also { ins.read(it) } }
                check(String(magic) == "GGUF") { "Not a GGUF file" }
                set(key, LlamaFileState.Ready)
            } catch (e: Exception) {
                Log.e(TAG, "Download ${file.key} failed", e)
                if (e is kotlinx.coroutines.CancellationException) {
                    set(key, LlamaFileState.NotDownloaded)
                } else {
                    part.delete()
                    set(key, LlamaFileState.Failed(e.message ?: "Download failed"))
                }
            }
        }
    }

    fun cancel(key: String) { jobs[key]?.cancel() }

    fun delete(key: String) {
        cancel(key)
        fileFor(key)?.let { f ->
            f.delete()
            File(f.parentFile, f.name + ".part").delete()
        }
        set(key, LlamaFileState.NotDownloaded)
    }

    // ─── naming / lookup ─────────────────────────────────────────

    private fun safe(s: String) = s.replace('/', '_').replace(Regex("""[^A-Za-z0-9._-]"""), "_")

    private fun repoDir(key: String): File {
        val repo = key.substringBefore('|')
        return File(root, repo.replace('/', '__').let { safe(it) })
    }

    private fun flatPath(key: String): String {
        val path = key.substringAfter('|', "")
        return path.replace('/', '__').let { safe(it) }
    }

    private fun fileFor(key: String): File? {
        if (!key.contains('|')) return null
        val dir = repoDir(key)
        val f = File(dir, flatPath(key))
        if (!f.isFile) {
            // repo.txt records the true repo id for display after a re-scan.
            runCatching {
                File(dir, "repo.txt").writeText(key.substringBefore('|'))
            }
        }
        return f
    }

    private fun set(key: String, state: LlamaFileState) = statesFlow.update { it + (key to state) }

    companion object { private const val TAG = "LlamaModels" }
}
