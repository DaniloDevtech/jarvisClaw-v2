package com.farzanshibu.meowclaw.llm.llama

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.farzanshibu.meowclaw.R
import com.farzanshibu.meowclaw.device.Notifier
import com.farzanshibu.meowclaw.graph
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

sealed interface ServerState {
    data object Stopped : ServerState
    data object Starting : ServerState
    data object Running : ServerState
    data class Failed(val reason: String) : ServerState
}

/**
 * Runs the prebuilt llama.cpp server as a child process on loopback.
 * No JNI: the binary is nativeLibraryDir/libllama-server.so, started via ProcessBuilder,
 * exposing OpenAI-compatible /v1/chat/completions on 127.0.0.1:<port>.
 * A crash in llama.cpp only stops the server — JarvisClaw survives.
 */
class LlamaServerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var process: Process? = null
    private var logJob: Job? = null
    private var pollJob: Job? = null
    private var currentPort: Int = 8089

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
            ACTION_STOP -> { stopServer(); stopSelf(); return START_NOT_STICKY }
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
        currentPort = port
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
                // Companion mmproj in the same folder (auto-paired by llama.cpp).
                val mmproj = model.parentFile?.listFiles { f ->
                    f.isFile && f.name.contains("mmproj", ignoreCase = true) && f.name.endsWith(".gguf", true)
                }?.firstOrNull()

                val args = mutableListOf(
                    server.absolutePath,
                    "-m", model.absolutePath,
                    "--host", "127.0.0.1",
                    "--port", port.toString(),
                    "--jinja",
                    "-c", "4096",
                    "--no-warmup",
                )
                mmproj?.let { args += listOf("--mmproj", it.absolutePath) }

                val logFile = File(filesDir, "llama-server.log")
                val pb = ProcessBuilder(args).apply {
                    directory(filesDir)
                    environment()["LD_LIBRARY_PATH"] = nativeDir
                    redirectErrorStream(true)
                    redirectOutput(logFile)
                }
                Log.i(TAG, "Starting: ${args.joinToString(" ")}")
                process = pb.start()

                // Probe: does this binary carry an OpenCL device? If yes, add --device OpenCL0.
                val hasOpenCl = probeOpenCl(nativeDir, logFile)
                if (hasOpenCl) {
                    Log.i(TAG, "OpenCL device present — restarting with --device OpenCL0")
                    process?.destroy()
                    args += listOf("--device", "OpenCL0")
                    process = ProcessBuilder(args).apply {
                        directory(filesDir)
                        environment()["LD_LIBRARY_PATH"] = nativeDir
                        redirectErrorStream(true)
                        redirectOutput(logFile)
                    }.start()
                }

                // Poll /v1/models until ready (max 60 s).
                var ready = false
                repeat(60) {
                    delay(1000)
                    if (process?.isAlive != true) { fail("llama-server exited early — see llama-server.log"); return@launch }
                    if (isReady(port)) { ready = true; return@repeat }
                }
                if (!ready) { fail("llama-server did not answer on port $port within 60 s"); return@launch }
                _state.value = ServerState.Running
                updateNotification("llama.cpp server running on :$port")
            } catch (e: Exception) {
                Log.e(TAG, "startServer failed", e)
                fail(e.message ?: "unknown error")
            }
        }
    }

    /** Runs the binary once with --list-devices and greps for an OpenCL device. */
    private fun probeOpenCl(nativeDir: String, logFile: File): Boolean {
        return runCatching {
            val out = File(logFile.parentFile, "llama-devices.log")
            val p = ProcessBuilder(File(nativeDir, "libllama-server.so").absolutePath, "--list-devices")
                .apply {
                    environment()["LD_LIBRARY_PATH"] = nativeDir
                    redirectErrorStream(true)
                    redirectOutput(out)
                }
                .start()
            p.waitFor()
            out.readText().contains("OpenCL", ignoreCase = true)
        }.getOrDefault(false)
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
        pollJob?.cancel(); logJob?.cancel()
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
            androidx.core.app.NotificationManagerCompat.from(this)
                .notify(Notifier.LLAMA_NOTIFICATION_ID, notification(text))
        }
    }
}
