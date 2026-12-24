package com.farzanshibu.meowclaw.llm.llama

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.farzanshibu.meowclaw.R
import com.farzanshibu.meowclaw.device.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

sealed interface ServerState {
    data object Stopped : ServerState
    data object Starting : ServerState
    data object Running : ServerState
    data class Failed(val reason: String) : ServerState
}

class LlamaServerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var process: Process? = null
    private var pollJob: Job? = null
    private var logJob: Job? = null

    companion object {
        private const val TAG = "LlamaServer"
        private const val ACTION_START = "com.farzanshibu.meowclaw.LLAMA_START"
        private const val ACTION_STOP = "com.farzanshibu.meowclaw.LLAMA_STOP"
        private const val EXTRA_MODEL = "model_path"
        private const val EXTRA_PORT = "port"

        private val _state = MutableStateFlow<ServerState>(ServerState.Stopped)
        val state: StateFlow<ServerState> = _state.asStateFlow()

        fun start(context: Context, modelPath: String, port: Int) {
            val i = Intent(context, LlamaServerService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_MODEL, modelPath)
                putExtra(EXTRA_PORT, port)
            }
            context.startForegroundService(i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, LlamaServerService::class.java).apply { action = ACTION_STOP })
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServer()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val model = intent.getStringExtra(EXTRA_MODEL).orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, 8089)
                startForeground(Notifier.LLAMA_NOTIFICATION_ID, notification("Starting llama.cpp server…"))
                startServer(model, port)
            }
        }
        return START_STICKY
    }

    private fun startServer(modelPath: String, port: Int) {
        stopServer()
        _state.value = ServerState.Starting
        scope.launch {
            try {
                val nativeDir = applicationInfo.nativeLibraryDir
                val server = File(nativeDir, "libllama-server.so")
                if (!server.isFile) {
                    fail("libllama-server.so not found in nativeLibraryDir")
                    return@launch
                }
                val model = File(modelPath)
                if (!model.isFile) {
                    fail("Model file missing: $modelPath")
                    return@launch
                }
                val mmproj = model.parentFile?.listFiles { f ->
                    f.isFile && f.name.contains("mmproj", ignoreCase = true) && f.name.endsWith(".gguf", true)
                }?.firstOrNull()

                val logFile = File(filesDir, "llama-server.log")
                val baseArgs = mutableListOf(
                    server.absolutePath,
                    "-m", model.absolutePath,
                    "--host", "127.0.0.1",
                    "--port", port.toString(),
                    "--jinja",
                    "-c", "16384",
                    "--no-warmup",
                )
                mmproj?.let { baseArgs += listOf("--mmproj", it.absolutePath) }

                val deviceText = listDevices(nativeDir)
                val openCl = if (deviceText.contains("GPUOpenCL")) "GPUOpenCL" else null
                Log.i(TAG, "OpenCL device: $openCl")

                val mtpArgs = if (supportsMtp(model)) {
                    Log.i(TAG, "MTP speculative decoding enabled for ${model.name}")
                    listOf("--spec-type", "draft-mtp")
                } else {
                    emptyList()
                }

                var started = false
                if (openCl != null) {
                    if (mtpArgs.isNotEmpty()) {
                        val args = baseArgs + mtpArgs + listOf("--device", openCl, "-ngl", "99")
                        started = launchAndWait(args, nativeDir, logFile, port, timeoutSec = 90)
                        if (!started) {
                            Log.w(TAG, "OpenCL+MTP start failed — retrying without MTP")
                            process?.destroy()
                            process = null
                        }
                    }
                    if (!started) {
                        val args = baseArgs + listOf("--device", openCl, "-ngl", "99")
                        started = launchAndWait(args, nativeDir, logFile, port, timeoutSec = 90)
                        if (!started) {
                            Log.w(TAG, "OpenCL start failed — falling back to CPU")
                            process?.destroy()
                            process = null
                        }
                    }
                }
                if (!started) {
                    val args = baseArgs + listOf("-ngl", "0")
                    started = launchAndWait(args, nativeDir, logFile, port, timeoutSec = 120)
                }
                if (!started) {
                    fail("llama-server did not become ready — see llama-server.log")
                    return@launch
                }
                _state.value = ServerState.Running
                updateNotification("llama.cpp server running on :$port")
            } catch (e: Exception) {
                Log.e(TAG, "startServer failed", e)
                fail(e.message ?: "unknown error")
            }
        }
    }

    /** Qwen MTP variants advertise the head in the filename or repository folder. */
    private fun supportsMtp(model: File): Boolean {
        val hint = (model.name + " " + model.parentFile?.name.orEmpty()).lowercase()
        return "mtp" in hint
    }

    private suspend fun launchAndWait(
        args: List<String>, nativeDir: String, logFile: File, port: Int, timeoutSec: Int,
    ): Boolean {
        val pb = ProcessBuilder(args).apply {
            directory(filesDir)
            environment()["LD_LIBRARY_PATH"] = "$nativeDir:/vendor/lib64"
            redirectErrorStream(true)
            redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
        }
        Log.i(TAG, "Starting: ${args.joinToString(" ")}")
        val p = pb.start()
        process = p
        val deadline = System.currentTimeMillis() + timeoutSec * 1000L
        while (System.currentTimeMillis() < deadline) {
            delay(1000)
            if (!p.isAlive) {
                Log.e(TAG, "llama-server exited early (code ${p.exitValue()}) — see llama-server.log")
                return false
            }
            if (isReady(port)) return true
        }
        Log.e(TAG, "Timed out waiting for llama-server on port $port")
        return false
    }

    private fun listDevices(nativeDir: String): String {
        val out = File(filesDir, "llama-devices.log")
        return runCatching {
            out.writeText("")
            val p = ProcessBuilder(File(nativeDir, "libllama-server.so").absolutePath, "--list-devices")
                .apply {
                    environment()["LD_LIBRARY_PATH"] = "$nativeDir:/vendor/lib64"
                    redirectErrorStream(true)
                    redirectOutput(ProcessBuilder.Redirect.appendTo(out))
                }
                .start()
            p.waitFor(15, TimeUnit.SECONDS)
            out.readText()
        }.onFailure { Log.w(TAG, "listDevices failed: ${it.message}") }.getOrDefault("")
    }

    private fun isReady(port: Int): Boolean = runCatching {
        val conn = URL("http://127.0.0.1:$port/v1/models").openConnection() as HttpURLConnection
        conn.connectTimeout = 1000
        conn.readTimeout = 1000
        conn.responseCode == 200
    }.getOrDefault(false)

    private fun fail(reason: String) {
        Log.e(TAG, "Failed: $reason")
        _state.value = ServerState.Failed(reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopServer() {
        pollJob?.cancel()
        logJob?.cancel()
        process?.destroy()
        process = null
        _state.value = ServerState.Stopped
    }

    override fun onDestroy() {
        stopServer()
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(text: String): Notification =
        NotificationCompat.Builder(this, Notifier.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle("llama.cpp server")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun updateNotification(text: String) {
        runCatching {
            NotificationManagerCompat.from(this)
                .notify(Notifier.LLAMA_NOTIFICATION_ID, notification(text))
        }
    }
}
