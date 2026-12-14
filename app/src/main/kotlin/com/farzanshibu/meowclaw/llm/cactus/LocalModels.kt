// app/src/main/kotlin/com/farzanshibu/meowclaw/llm/cactus/LocalModels.kt
package com.farzanshibu.meowclaw.llm.cactus

import android.content.Context
import android.os.Build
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
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

// ... (enum Runtime and data class LocalModel remain the same) ...

object LocalModelCatalog {
    val models = listOf(
        LocalModel(
            "whistle-stt", "Whistle STT", Runtime.V2, "whistle", // <-- MUST BE V2
            "main", "whistle.cact", 0, 
            "b6e02f048568ac5d01a2042556c658061e699acbc0aa2a1439f52f3d461dffeb",
            audio = true, note = "Ultra-fast on-device speech-to-text.",
        ),
        // ... other models ...
    )
    // ...
}

class LocalModelManager(context: Context) {
    // ... (setup remains the same) ...

    fun download(model: LocalModel) {
        if (jobs[model.id]?.isActive == true) return
        jobs[model.id] = scope.launch {
            val zip = File(cache, "${model.id}.zip")
            try {
                set(model.id, ModelState.Downloading(0f))
                cache.mkdirs()
                fetch(model, zip)
                set(model.id, ModelState.Extracting)
                
                val target = dir(model)
                target.deleteRecursively()
                target.mkdirs()
                
                if (model.file.endsWith(".cact")) {
                    if (!zip.renameTo(File(target, model.file))) {
                        error("Could not move the CACT model to its target directory")
                    }

                    // Download the CRITICAL config.json
                    val configUrl = "https://huggingface.co/Cactus-Compute/${model.repo}/resolve/${model.revision}/config.json"
                    val configJsonFile = File(target, "config.json")
                    try {
                        http.newCall(Request.Builder().url(configUrl).build()).execute().use { resp ->
                            if (resp.isSuccessful) {
                                resp.body?.bytes()?.let { configJsonFile.writeBytes(it) }
                                Log.d(TAG, "Downloaded config.json for ${model.id}")
                            } else {
                                Log.e(TAG, "Failed to download config.json: HTTP ${resp.code}")
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Exception downloading config.json", e)
                    }
                    // DELETE config.txt to prevent the engine from reading the wrong file
                    File(target, "config.txt").delete()

                } else {
                    // ... (zip bundle logic remains the same) ...
                }
                
                zip.delete()
                set(model.id, ModelState.Ready)
            } catch (e: Exception) {
                Log.e(TAG, "Model ${model.id} failed", e)
                set(model.id, if (e is kotlinx.coroutines.CancellationException) ModelState.NotDownloaded else ModelState.Failed(e.message ?: "Download failed"))
            }
        }
    }
    // ... (rest of the file remains the same) ...
}
